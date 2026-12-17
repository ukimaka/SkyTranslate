package ru.skytranslate.core.wiki;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.skytranslate.core.cache.TranslationStore;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.llm.LlmClient;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.service.TranslationService;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class WikiRagTest {
	private static String param(String query, String key) {
		if (query == null) return "";
		for (String kv : query.split("&")) {
			int i = kv.indexOf('=');
			if (i > 0 && kv.substring(0, i).equals(key)) return URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
		}
		return "";
	}

	@Test
	void autoModeAddsWikiContextAndOnDemandSkipsIt(@TempDir Path dir) throws Exception {
		Config cfg = new Config();
		cfg.llmEnabled = true;
		cfg.wiki.enabled = true;
		cfg.wiki.mode = "AUTO";
		AtomicInteger wikiSearchCalls = new AtomicInteger();
		AtomicInteger wikiExtractCalls = new AtomicInteger();
		AtomicReference<String> llmBody = new AtomicReference<>();
		AtomicReference<String> lastSearch = new AtomicReference<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/api.php", ex -> {
			try {
				String q = ex.getRequestURI().getRawQuery();
				String action = param(q, "action");
				String json;
				if (q.contains("list=search")) {
					wikiSearchCalls.incrementAndGet();
					lastSearch.set(param(q, "srsearch"));
					json = "{\"query\":{\"search\":[{\"title\":\"Test Sword\",\"snippet\":\"A test sword\",\"pageid\":1}]}}";
				} else {
					wikiExtractCalls.incrementAndGet();
					json = "{\"query\":{\"pages\":{\"1\":{\"title\":\"Test Sword\",\"extract\":\"Test Sword is a legendary sword that deals bonus damage to undead.\"}}}}";
				}
				byte[] out = json.getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, out.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(out); }
			} catch (Throwable t) { t.printStackTrace(); }
		});
		server.createContext("/chat/completions", ex -> {
			try {
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				llmBody.set(body);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) tr.addProperty(el.getAsJsonObject().get("id").getAsString(), "Тестовый меч наносит урон нежити.");
				JsonObject root = new JsonObject();
				JsonObject msg = new JsonObject(); msg.addProperty("role", "assistant"); msg.addProperty("content", "{\"translations\":" + tr + "}");
				JsonArray choices = new JsonArray(); JsonObject ch = new JsonObject(); ch.add("message", msg); choices.add(ch); root.add("choices", choices);
				JsonObject usage = new JsonObject(); usage.addProperty("prompt_tokens", 50); usage.addProperty("completion_tokens", 10); root.add("usage", usage);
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
			cfg.providers.active = "custom";
			cfg.providers.custom.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			cfg.providers.custom.model = "test-model";
			store = new TranslationStore(dir.resolve("skytranslate.db"), dir.resolve("native"));
			WikiClient wiki = new WikiClient(cfg, store, "http://127.0.0.1:" + server.getAddress().getPort() + "/api.php");
			svc = new TranslationService(new BaseData(), store, cfg, new LlmClient(cfg, () -> "test-key"));
			svc.setWiki(wiki);
			CountDownLatch latch = new CountDownLatch(1);
			List<TranslationService.Event> events = new ArrayList<>();
			svc.setListener(ev -> { synchronized (events) { events.add(ev); } latch.countDown(); });
			svc.translateBatch(List.of(new TranslationService.Query(TranslationKind.LORE_LINE, "Test Sword is a legendary sword that deals bonus damage to undead.")),
					"Hypixel SkyBlock item tooltip: Test Sword", "tooltip", null);
			assertTrue(latch.await(10, TimeUnit.SECONDS), "LLM response expected; lastError=" + svc.lastError());
			synchronized (events) { assertEquals(1, events.size()); assertEquals("Тестовый меч наносит урон нежити.", events.get(0).translation()); }
			assertEquals("Test Sword", lastSearch.get(), "поиск по вики должен идти по названию предмета");
			assertTrue(wikiSearchCalls.get() >= 1, "AUTO должен сходить в вики");
			assertTrue(wikiExtractCalls.get() >= 1);
			assertNotNull(llmBody.get());
			assertTrue(llmBody.get().contains("<wiki>"), "в контекст LLM должен попасть блок вики");
			assertTrue(llmBody.get().contains("deals bonus damage to undead"), "выдержка вики должна попасть в контекст");

			// ON_DEMAND: обычный перевод без вики.
			cfg.wiki.mode = "ON_DEMAND";
			int beforeSearch = wikiSearchCalls.get();
			llmBody.set(null);
			CountDownLatch l2 = new CountDownLatch(1);
			svc.setListener(ev -> l2.countDown());
			svc.translateBatch(List.of(new TranslationService.Query(TranslationKind.LORE_LINE, "Another line of lore.")),
					"Hypixel SkyBlock item tooltip: Other Sword", "tooltip", null);
			assertTrue(l2.await(10, TimeUnit.SECONDS));
			assertEquals(beforeSearch, wikiSearchCalls.get(), "ON_DEMAND не должен звать вики для обычного перевода");
			assertNotNull(llmBody.get());
			assertFalse(llmBody.get().contains("deals bonus damage to undead"), "в ON_DEMAND выдержка вики не добавляется");
			assertFalse(llmBody.get().contains("--- Статья: Test Sword"), "в ON_DEMAND контекст вики не добавляется");
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
