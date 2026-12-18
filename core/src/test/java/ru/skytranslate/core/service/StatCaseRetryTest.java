package ru.skytranslate.core.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.skytranslate.core.cache.TranslationStore;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.data.BaseLoader;
import ru.skytranslate.core.llm.LlmClient;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Сквозная регрессия падежей: модель вернула именительный падеж («Обучаемость бою»,
 * «Скорость добычи»), а TranslationService до валидации/кэша/показа исправляет его
 * по английскому контексту и не делает лишних ретраев.
 */
class StatCaseRetryTest {
	private static BaseData base() {
		for (Path p : new Path[]{Path.of("data_snapshot"), Path.of("../data_snapshot"), Path.of("../../data_snapshot")}) {
			if (Files.isDirectory(p.resolve("items_by_category"))) return BaseLoader.loadDirectory(p);
		}
		throw new IllegalStateException("data_snapshot not found");
	}

	@Test
	void fixesNominativeStatsBeforeCacheAndDoesNotRetry(@TempDir Path dir) throws Exception {
		BaseData b = base();
		AtomicInteger requests = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		List<TranslationService.Event> events = new ArrayList<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				requests.incrementAndGet();
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				String text = user;
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					JsonObject it = el.getAsJsonObject();
					String src = it.get("text").getAsString();
					String out;
					// В запрос статы уходят уже предпереведёнными: «обучаемости бою», «скорости добычи».
					if (src.contains("обучаемости бою") || src.contains("Обучаемость бою")) {
						out = "Даёт ⟦n0⟧☯ Обучаемость бою против Эндерменов.";
					} else if (src.contains("Mining Speed Boost") || src.contains("добычи Boost")) {
						out = "Способность: Ускорение Скорость добычи ПКМ";
					} else if (src.contains("скорости добычи") || src.contains("Скорость добычи")) {
						out = "Даёт ⟦n0⟧  Скорость добычи на 15 с.";
					} else {
						out = "Перевод";
					}
					tr.addProperty(it.get("id").getAsString(), out);
				}
				JsonObject root = new JsonObject();
				JsonObject msg = new JsonObject();
				msg.addProperty("role", "assistant");
				msg.addProperty("content", "{\"translations\":" + tr + "}");
				JsonObject ch = new JsonObject();
				ch.add("message", msg);
				JsonArray choices = new JsonArray();
				choices.add(ch);
				root.add("choices", choices);
				JsonObject usage = new JsonObject();
				usage.addProperty("prompt_tokens", 10);
				usage.addProperty("completion_tokens", 5);
				root.add("usage", usage);
				byte[] out = root.toString().getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, out.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(out); }
			} catch (Throwable t) { t.printStackTrace(); }
		});
		server.start();
		TranslationStore store = null;
		TranslationService svc = null;
		try {
			Config cfg = new Config();
			cfg.llmEnabled = true;
			cfg.safeMode = true;
			cfg.providers.active = "custom";
			cfg.providers.custom.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			cfg.providers.custom.model = "test-model";
			cfg.providers.custom.apiKey = "k";
			store = new TranslationStore(dir.resolve("c.db"), dir.resolve("native"));
			svc = new TranslationService(b, store, cfg, new LlmClient(cfg, () -> "k"));
			svc.setListener(ev -> { synchronized (events) { events.add(ev); done.countDown(); } });
			var qs = List.of(
					new TranslationService.Query(TranslationKind.LORE_LINE, "Gain +45☯ Combat Wisdom against Endermen."),
					new TranslationService.Query(TranslationKind.ABILITY, "Ability: Mining Speed Boost RIGHT CLICK"),
					new TranslationService.Query(TranslationKind.LORE_LINE, "Grants +250%  Mining Speed for 15s."));
			svc.translateBatch(qs, "Hypixel SkyBlock item tooltip: Test", "tooltip", null);
			assertTrue(done.await(10, TimeUnit.SECONDS), "mock LLM должен ответить; lastError=" + svc.lastError());
			assertEquals(1, requests.get(), "после пост-коррекции TermValidator не должен требовать ретрая");
			assertEquals(3, events.size());
			assertEquals("Даёт +45☯ обучаемости бою против Эндерменов.", events.get(0).translation());
			assertEquals("Способность: Ускорение скорости добычи ПКМ", events.get(1).translation());
			assertEquals("Даёт +250%  скорости добычи на 15 с.", events.get(2).translation());
			// В кэше лежит уже исправленный вариант, повторный показ не шлёт запрос.
			var r = svc.translate(TranslationKind.LORE_LINE, "Gain +45☯ Combat Wisdom against Endermen.");
			assertEquals(TranslationService.Origin.LLM, r.origin());
			assertEquals("Даёт +45☯ обучаемости бою против Эндерменов.", r.text());
			assertEquals(1, requests.get());
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
