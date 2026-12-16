package ru.skytranslate.mc;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.text.TextNormalizer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Словарь ванильных названий из языковых файлов игры (en_us.json -> ru_ru.json).
 * Используется как fallback для предметов/мобов/эффектов, которых нет в ручной базе; LLM не вызывается.
 */
public final class VanillaNames {
	private VanillaNames() {}

	public static Map<String, String> load() {
		Map<String, String> out = new LinkedHashMap<>();
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null || mc.getResourceManager() == null) return out;
			Map<String, String> en = readLang(mc, "en_us");
			Map<String, String> ru = readLang(mc, "ru_ru");
			if (en.isEmpty() || ru.isEmpty()) {
				SkyTranslateMod.LOGGER.warn("Vanilla names: language files not found (en={}, ru={})", en.size(), ru.size());
				return out;
			}
			String[] prefixes = {"item.minecraft.", "block.minecraft.", "entity.minecraft.", "effect.minecraft."};
			for (String prefix : prefixes) {
				for (var e : en.entrySet()) {
					if (!e.getKey().startsWith(prefix)) continue;
					String enName = e.getValue();
					String ruName = ru.get(e.getKey());
					if (enName == null || ruName == null) continue;
					enName = enName.trim();
					ruName = ruName.trim();
					if (enName.isEmpty() || ruName.isEmpty() || enName.equals(ruName)) continue;
					if (enName.indexOf('%') >= 0 || ruName.indexOf('%') >= 0) continue;
					if (enName.length() > 80 || ruName.length() > 120) continue;
					out.putIfAbsent(TextNormalizer.normalizeKey(enName), ruName);
				}
			}
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Vanilla names load failed: {}", t.toString());
		}
		return out;
	}

	private static Map<String, String> readLang(Minecraft mc, String code) {
		Map<String, String> map = new LinkedHashMap<>();
		try {
			Identifier id = Identifier.fromNamespaceAndPath("minecraft", "lang/" + code + ".json");
			Optional<net.minecraft.server.packs.resources.Resource> res = mc.getResourceManager().getResource(id);
			if (res.isEmpty()) return map;
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(res.get().open(), StandardCharsets.UTF_8))) {
				JsonElement root = JsonParser.parseReader(reader);
				if (!root.isJsonObject()) return map;
				JsonObject obj = root.getAsJsonObject();
				for (var e : obj.entrySet()) {
					if (e.getValue() == null || !e.getValue().isJsonPrimitive()) continue;
					try { map.put(e.getKey(), e.getValue().getAsString()); } catch (Exception ignored) { }
				}
			}
		} catch (Throwable ignored) { }
		return map;
	}
}
