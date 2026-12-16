package ru.skytranslate.mc;

import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.data.BaseLoader;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Загрузка базы: bundled jar -> (более новый) скачанный base -> локальные CSV переводчика. */
public final class DataResources {
	private DataResources() {}

	public record Loaded(BaseData data, String dataVersion, int formatVersion) {}

	private static final String BUNDLED_ROOT = "assets/skytranslate/data/";

	public static Loaded load(Path configDir) {
		Map<String, byte[]> files = new LinkedHashMap<>();
		String version = "0";
		int format = 1;
		// 1. База в jar
		Map<String, byte[]> bundled = readPack(BUNDLED_ROOT, null);
		long bundledVer = versionFrom(bundled.get("manifest.json"));
		if (!bundled.isEmpty()) {
			files.putAll(bundled);
			version = Long.toString(bundledVer);
			format = formatFrom(bundled.get("manifest.json"));
		}
		// 2. Скачанная база (config/skytranslate/base)
		Path downloaded = configDir.resolve("base");
		if (Files.isDirectory(downloaded)) {
			Map<String, byte[]> d = readPack(null, downloaded);
			long dv = versionFrom(d.get("manifest.json"));
			if (!d.isEmpty() && bundled.isEmpty() || dv > bundledVer) {
				Map<String, byte[]> withoutOld = new LinkedHashMap<>(d);
				files = new LinkedHashMap<>(withoutOld);
				version = Long.toString(dv);
				format = formatFrom(d.get("manifest.json"));
			}
		}
		// 3. Локальные CSV поверх (config/skytranslate/data)
		Path local = configDir.resolve("data");
		if (Files.isDirectory(local)) {
			try (var stream = Files.walk(local)) {
				List<Path> localFiles = stream.filter(Files::isRegularFile).sorted().toList();
				for (Path p : localFiles) {
					String rel = local.relativize(p).toString().replace('\\', '/');
					String low = rel.toLowerCase(Locale.ROOT);
					if (low.endsWith(".csv")) {
						String key = rel;
						if (!key.startsWith("items_by_category/") && !key.substring(key.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT).startsWith("glossary")) {
							key = "items_by_category/" + key;
						}
						byte[] bytes = Files.readAllBytes(p);
						files.put(key, bytes);
					} else if (low.endsWith("manifest.json")) {
						byte[] bytes = Files.readAllBytes(p);
						long lv = versionFrom(bytes);
						if (lv > Long.parseLong(version)) { version = Long.toString(lv); format = formatFrom(bytes); }
					}
				}
			} catch (Exception ignored) { }
		}
		BaseData base = BaseLoader.load(files);
		base.dataVersion = version;
		base.formatVersion = format;
		return new Loaded(base, version, format);
	}

	private static Map<String, byte[]> readPack(String resourceRoot, Path dir) {
		Map<String, byte[]> out = new LinkedHashMap<>();
		try {
			if (resourceRoot != null) {
				ClassLoader cl = SkyTranslateMod.class.getClassLoader();
				byte[] idx;
				try (InputStream in = cl.getResourceAsStream(resourceRoot + "index.txt")) {
					if (in == null) return out;
					idx = in.readAllBytes();
				}
				for (String line : new String(idx, StandardCharsets.UTF_8).split("\\R")) {
					String rel = line.trim();
					if (rel.isEmpty()) continue;
					try (InputStream in = cl.getResourceAsStream(resourceRoot + rel)) {
						if (in != null) out.put(rel, in.readAllBytes());
					}
				}
				try (InputStream in = cl.getResourceAsStream(resourceRoot + "manifest.json")) {
					if (in != null) out.put("manifest.json", in.readAllBytes());
				}
			} else if (dir != null) {
				Path idx = dir.resolve("index.txt");
				if (Files.isRegularFile(idx)) {
					for (String line : Files.readAllLines(idx, StandardCharsets.UTF_8)) {
						String rel = line.trim();
						if (rel.isEmpty()) continue;
						Path p = dir.resolve(rel).normalize();
						if (!p.startsWith(dir.normalize()) || !Files.isRegularFile(p)) continue;
						out.put(rel, Files.readAllBytes(p));
					}
				}
				Path man = dir.resolve("manifest.json");
				if (Files.isRegularFile(man)) out.put("manifest.json", Files.readAllBytes(man));
			}
		} catch (Exception ignored) { }
		return out;
	}

	private static long versionFrom(byte[] manifest) {
		if (manifest == null) return 0L;
		try {
			String s = new String(manifest, StandardCharsets.UTF_8);
			int i = s.indexOf("\"data_version\"");
			if (i < 0) return 0L;
			int c = s.indexOf(':', i);
			if (c < 0) return 0L;
			int j = c + 1;
			while (j < s.length() && Character.isWhitespace(s.charAt(j))) j++;
			String raw;
			if (j < s.length() && s.charAt(j) == '"') {
				int e = s.indexOf('"', j + 1);
				if (e < 0) return 0L;
				raw = s.substring(j + 1, e);
			} else {
				int e = j;
				while (e < s.length() && (Character.isDigit(s.charAt(e)) || s.charAt(e) == '.')) e++;
				raw = s.substring(j, e);
			}
			String v = raw.replaceAll("[^0-9]", "");
			return v.isEmpty() ? 0L : Long.parseLong(v);
		} catch (Exception e) { return 0L; }
	}

	private static int formatFrom(byte[] manifest) {
		if (manifest == null) return 1;
		try {
			String s = new String(manifest, StandardCharsets.UTF_8);
			int i = s.indexOf("\"format_version\"");
			if (i < 0) return 1;
			int c = s.indexOf(':', i);
			if (c < 0) return 1;
			int e = c + 1;
			while (e < s.length() && (s.charAt(e) == ' ' || s.charAt(e) == '\t')) e++;
			int st = e;
			while (e < s.length() && Character.isDigit(s.charAt(e))) e++;
			return e > st ? Integer.parseInt(s.substring(st, e)) : 1;
		} catch (Exception e) { return 1; }
	}
}
