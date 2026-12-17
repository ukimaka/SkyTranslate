package ru.skytranslate.core.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.data.BaseLoader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Обновление базы из data-релиза GitHub без пересборки мода:
 * release API -> manifest.json -> ZIP -> SHA-256 -> безопасная распаковка -> проверка -> бэкап -> атомарная замена.
 * Не зависит от Minecraft; MC-слой только вызывает checkAndUpdate() в фоне и подменяет BaseData.
 */
public final class DataUpdater {
	public record Outcome(boolean updated, boolean upToDate, String message, BaseData base, String version, Path baseDir) {}

	private final Config cfg;
	private final Path configDir;
	private final long currentVersion;
	private final String currentVersionText;
	private final HttpClient http;

	public DataUpdater(Config cfg, Path configDir, String currentVersionText) {
		this.cfg = cfg;
		this.configDir = configDir;
		this.currentVersionText = currentVersionText == null ? "0" : currentVersionText;
		this.currentVersion = parseVersion(this.currentVersionText);
		this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();
	}

	public Outcome checkAndUpdate() {
		return checkAndUpdate(false);
	}

	/**
	 * @param force true — скачать и применить data-релиз с GitHub даже если версия та же
	 *              (кнопка «Обновить базу переводов»); false — только если версия новее (автообновление).
	 */
	public Outcome checkAndUpdate(boolean force) {
		try {
			String api = cfg.update.apiBase == null || cfg.update.apiBase.isBlank() ? "https://api.github.com" : cfg.update.apiBase.trim();
			while (api.endsWith("/")) api = api.substring(0, api.length() - 1);
			String repo = cfg.update.repo == null ? "" : cfg.update.repo.trim();
			if (repo.isEmpty()) return new Outcome(false, true, "Не указан репозиторий базы", null, currentVersionText, null);
			String releaseUrl = api + "/repos/" + repo + "/releases/latest";
			HttpResult rel = get(releaseUrl);
			if (rel.status == 404) {
				cfg.update.lastCheckEpoch = Instant.now().getEpochSecond();
				return new Outcome(false, true, "Опубликованных data-релизов пока нет", null, currentVersionText, null);
			}
			if (rel.status / 100 != 2) {
				return new Outcome(false, false, "GitHub API: HTTP " + rel.status + (rel.status == 403 ? " (лимит запросов?)" : ""), null, currentVersionText, null);
			}
			JsonObject release = JsonParser.parseString(rel.body).getAsJsonObject();
			JsonArray assets = release.has("assets") && release.get("assets").isJsonArray() ? release.getAsJsonArray("assets") : new JsonArray();
			String manifestUrl = null;
			String fallbackZipUrl = null, fallbackZipName = null;
			for (JsonElement el : assets) {
				if (!el.isJsonObject()) continue;
				JsonObject a = el.getAsJsonObject();
				String name = a.has("name") ? a.get("name").getAsString() : "";
				String url = a.has("browser_download_url") ? a.get("browser_download_url").getAsString() : "";
				if (url.isBlank()) continue;
				if (name.equalsIgnoreCase("manifest.json")) manifestUrl = url;
				else if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) { fallbackZipUrl = url; fallbackZipName = name; }
			}
			if (manifestUrl == null) return new Outcome(false, false, "В релизе нет manifest.json", null, currentVersionText, null);
			HttpResult man = get(manifestUrl);
			if (man.status / 100 != 2) return new Outcome(false, false, "Не удалось скачать manifest.json: HTTP " + man.status, null, currentVersionText, null);
			JsonObject m = JsonParser.parseString(man.body).getAsJsonObject();
			long version = parseVersion(m.has("data_version") ? m.get("data_version").getAsString() : "0");
			int format = m.has("format_version") ? m.get("format_version").getAsInt() : 1;
			String assetName = m.has("asset") ? m.get("asset").getAsString() : fallbackZipName;
			String assetUrl = null;
			if (assetName != null) {
				for (JsonElement el : assets) {
					if (!el.isJsonObject()) continue;
					JsonObject a = el.getAsJsonObject();
					if (a.has("name") && assetName.equals(a.get("name").getAsString()) && a.has("browser_download_url")) {
						assetUrl = a.get("browser_download_url").getAsString();
						break;
					}
				}
			}
			if (assetUrl == null) assetUrl = fallbackZipUrl;
			if (assetUrl == null) return new Outcome(false, false, "В релизе нет ZIP-ассета", null, currentVersionText, null);
			String expectedSha = m.has("sha256") ? m.get("sha256").getAsString().trim().toLowerCase(Locale.ROOT) : "";
			if (!force && version <= currentVersion && !(version == 0 && currentVersion == 0)) {
				cfg.update.lastCheckEpoch = Instant.now().getEpochSecond();
				return new Outcome(false, true, "База актуальна (версия " + version + ")", null, currentVersionText, null);
			}
			if (format > 1) return new Outcome(false, false, "Формат базы " + format + " новее, чем поддерживает мод (1). Обновите мод.", null, currentVersionText, null);
			if (expectedSha.isEmpty()) return new Outcome(false, false, "В manifest.json нет sha256 — обновление отклонено", null, currentVersionText, null);
			HttpResult zip = getBytes(assetUrl, 80 * 1024 * 1024);
			if (zip.status / 100 != 2) return new Outcome(false, false, "Не удалось скачать базу: HTTP " + zip.status, null, currentVersionText, null);
			String actualSha = sha256(zip.bytes);
			if (!expectedSha.equals(actualSha)) return new Outcome(false, false, "SHA-256 не совпал — обновление отклонено", null, currentVersionText, null);

			Path baseDir = configDir.resolve("base");
			Path staging = configDir.resolve("base.new-" + version + "-" + System.currentTimeMillis());
			Path backups = configDir.resolve("backups");
			Files.createDirectories(configDir);
			try {
				extractZip(zip.bytes, staging);
				if (!Files.isRegularFile(staging.resolve("items_by_category").resolve("accessories.csv")) || !Files.isRegularFile(staging.resolve("index.txt"))) {
					return new Outcome(false, false, "В ZIP нет обязательных файлов базы", null, currentVersionText, null);
				}
				BaseData loaded;
				try {
					loaded = BaseLoader.loadDirectory(staging);
				} catch (Exception e) {
					return new Outcome(false, false, "Новая база не прошла проверку: " + e.getMessage(), null, currentVersionText, null);
				}
				if (loaded.itemsByName.size() < 100 || loaded.abilities.isEmpty()) {
					return new Outcome(false, false, "Новая база выглядит неполной — обновление отклонено", null, currentVersionText, null);
				}
				Files.createDirectories(backups);
				Path old = null;
				if (Files.isDirectory(baseDir)) {
					String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(Instant.now());
					Path backup = backups.resolve("base-" + currentVersion + "-" + stamp);
					Files.move(baseDir, backup);
					old = backup;
				}
				try {
					Files.move(staging, baseDir, StandardCopyOption.ATOMIC_MOVE);
				} catch (Exception e) {
					Files.move(staging, baseDir);
				}
				cfg.update.lastCheckEpoch = Instant.now().getEpochSecond();
				cfg.update.installedVersion = Long.toString(version);
				return new Outcome(true, false, "База переводов обновлена: версия " + version + " (бэкап: " + (old == null ? "—" : old.getFileName()) + ")", loaded, Long.toString(version), baseDir);
			} finally {
				try { if (Files.exists(staging)) deleteTree(staging); } catch (Exception ignored) { }
			}
		} catch (Exception e) {
			return new Outcome(false, false, "Ошибка обновления: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), null, currentVersionText, null);
		}
	}

	private record HttpResult(int status, byte[] bytes, String body) {}

	private HttpResult get(String url) throws IOException, InterruptedException {
		// GitHub отдаёт manifest.json как application/octet-stream (и больше 4 КБ), поэтому
		// тело всегда декодируем как UTF-8, не глядя на Content-Type.
		HttpRequest req = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(45))
				.header("User-Agent", "SkyTranslate/0.1 (+https://github.com/ukimaka/SkyTranslate)")
				.header("Accept", "application/json, application/octet-stream, */*")
				.GET().build();
		HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
		byte[] bytes = resp.body() == null ? new byte[0] : resp.body();
		if (bytes.length > 2 * 1024 * 1024) throw new IOException("Ответ слишком большой");
		return new HttpResult(resp.statusCode(), bytes, new String(bytes, StandardCharsets.UTF_8));
	}

	private HttpResult getBytes(String url, int maxBytes) throws IOException, InterruptedException {
		HttpRequest req = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(45))
				.header("User-Agent", "SkyTranslate/0.1 (+https://github.com/ukimaka/SkyTranslate)")
				.header("Accept", "application/json, application/octet-stream, */*")
				.GET().build();
		HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
		try (InputStream in = resp.body()) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			int n, total = 0;
			while ((n = in.read(buf)) > 0) {
				total += n;
				if (total > maxBytes) throw new IOException("Ответ слишком большой");
				out.write(buf, 0, n);
			}
			byte[] bytes = out.toByteArray();
			String body = "";
			String ct = resp.headers().firstValue("Content-Type").orElse("");
			if (ct.contains("json") || ct.contains("text") || bytes.length < 4096) {
				body = new String(bytes, StandardCharsets.UTF_8);
			}
			return new HttpResult(resp.statusCode(), bytes, body);
		}
	}

	private static void extractZip(byte[] zip, Path target) throws IOException {
		Files.createDirectories(target);
		Path normTarget = target.toAbsolutePath().normalize();
		long total = 0;
		try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
			ZipEntry e;
			while ((e = zis.getNextEntry()) != null) {
				String name = e.getName().replace('\\', '/');
				if (e.isDirectory()) continue;
				if (name.startsWith("/") || name.contains("..")) throw new IOException("Небезопасный путь в ZIP: " + name);
				boolean allowed = name.equals("manifest.json") || name.equals("index.txt")
						|| name.startsWith("items_by_category/") || name.equals("glossary_draft.csv") || name.equals("glossary.csv");
				if (!allowed) continue;
				Path out = normTarget.resolve(name).normalize();
				if (!out.startsWith(normTarget)) throw new IOException("Небезопасный путь в ZIP");
				Files.createDirectories(out.getParent());
				ByteArrayOutputStream data = new ByteArrayOutputStream();
				byte[] buf = new byte[8192];
				int n;
				while ((n = zis.read(buf)) > 0) {
					total += n;
					if (total > 120 * 1024 * 1024) throw new IOException("ZIP слишком большой");
					data.write(buf, 0, n);
				}
				Files.write(out, data.toByteArray());
			}
		}
	}

	private static void deleteTree(Path dir) throws IOException {
		if (!Files.exists(dir)) return;
		try (var s = Files.walk(dir)) {
			s.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) { } });
		}
	}

	public static String sha256(byte[] bytes) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			StringBuilder b = new StringBuilder();
			for (byte x : md.digest(bytes)) b.append(String.format("%02x", x));
			return b.toString();
		} catch (Exception e) { return ""; }
	}

	public static long parseVersion(String s) {
		if (s == null) return 0;
		String v = s.replaceAll("[^0-9]", "");
		if (v.isEmpty()) return 0;
		try { return Long.parseLong(v.length() > 18 ? v.substring(0, 18) : v); } catch (Exception e) { return 0; }
	}
}
