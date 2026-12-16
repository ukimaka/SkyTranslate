package ru.skytranslate.mc;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.cache.MissingEntry;
import ru.skytranslate.core.cache.StoredTranslation;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Локальный debug-дамп для багрепортов: версии, конфиг без API-ключа, счётчики, последние непереведённые,
 * последний наведённый предмет/строка чата, расход LLM. Пишется только по команде/кнопке в skytranslate/dumps/.
 * Содержимое может включать тексты предметов/чата — не публикуй дамп без просмотра.
 */
public final class DebugDump {
	private DebugDump() {}

	public static Path write(SkyTranslateClient client) throws Exception {
		Path dir = client.gameDir().resolve("skytranslate").resolve("dumps");
		Files.createDirectories(dir);
		String name = "dump-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".json";
		Path file = dir.resolve(name);

		JsonObject root = new JsonObject();
		root.addProperty("format", 1);
		root.addProperty("created_at", Instant.now().toString());
		root.addProperty("mod_version", SkyTranslateMod.VERSION);
		root.addProperty("base_version", client.base() == null ? "" : client.base().dataVersion);
		root.addProperty("base_format", client.base() == null ? 0 : client.base().formatVersion);
		root.addProperty("initialized", client.initialized());
		root.addProperty("init_error", client.initError() == null ? "" : client.initError());

		JsonObject counts = new JsonObject();
		if (client.base() != null) {
			counts.addProperty("items_by_name", client.base().itemsByName.size());
			counts.addProperty("by_name", client.base().byName.size());
			counts.addProperty("abilities", client.base().abilities.size());
			counts.addProperty("stats", client.base().stats.size());
			counts.addProperty("glossary", client.base().glossary.size());
			counts.addProperty("vanilla_names", client.base().vanillaNames.size());
			counts.addProperty("warnings", client.base().warnings.size());
		}
		counts.addProperty("cache_entries", client.store() == null ? 0 : client.store().count());
		counts.addProperty("cache_auto", client.store() == null ? 0 : client.store().countAuto());
		counts.addProperty("missing", client.store() == null ? 0 : client.store().missingCount());
		counts.addProperty("user_glossary", client.store() == null ? 0 : client.store().userGlossaryAll().size());
		root.add("counts", counts);

		try {
			Gson gson = new GsonBuilder().disableHtmlEscaping().create();
			JsonElement cfg = gson.toJsonTree(client.config());
			if (cfg.isJsonObject()) {
				JsonObject o = cfg.getAsJsonObject();
				if (o.has("provider") && o.get("provider").isJsonObject()) {
					o.getAsJsonObject("provider").remove("apiKey");
				}
				root.add("config", o);
			}
		} catch (Throwable ignored) { }

		if (client.store() != null) {
			long[] usage = client.store().usageToday();
			JsonObject u = new JsonObject();
			u.addProperty("requests", usage[0]);
			u.addProperty("prompt_tokens", usage[1]);
			u.addProperty("completion_tokens", usage[2]);
			root.add("usage_today", u);
			JsonArray missing = new JsonArray();
			for (MissingEntry m : client.store().missing(20)) {
				JsonObject o = new JsonObject();
				o.addProperty("kind", m.kind());
				o.addProperty("text", m.sourceText());
				o.addProperty("surface", m.surface() == null ? "" : m.surface());
				o.addProperty("count", m.count());
				missing.add(o);
			}
			root.add("missing_top20", missing);
		}
		root.addProperty("update_status", client.updateStatus() == null ? "" : client.updateStatus());
		HoverCapture.Capture cap = HoverCapture.fresh(15 * 60 * 1000L);
		if (cap != null) {
			JsonObject h = new JsonObject();
			h.addProperty("chat", cap.chat());
			h.addProperty("name", cap.name());
			h.addProperty("item_id", cap.itemId() == null ? "" : cap.itemId());
			h.addProperty("lore_lines", cap.lore().size());
			JsonArray lore = new JsonArray();
			for (String s : cap.lore()) lore.add(s);
			h.add("lore", lore);
			root.add("last_hover", h);
		}
		SkyTranslateMod.LOGGER.info("Debug dump written: {}", file);
		Files.writeString(file, new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root), StandardCharsets.UTF_8);
		return file;
	}
}
