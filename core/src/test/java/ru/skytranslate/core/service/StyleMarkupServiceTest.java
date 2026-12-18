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
import ru.skytranslate.core.llm.LlmClient;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Стилевая разметка проходит через LLM; сломанная разметка/иконки — повтор, готовый ответ кэшируется. */
class StyleMarkupServiceTest {
	@Test
	void brokenMarkupRetriedAndGoodCached(@TempDir Path dir) throws Exception {
		AtomicInteger requests = new AtomicInteger();
		AtomicReference<String> lastRequest = new AtomicReference<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				int n = requests.incrementAndGet();
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				lastRequest.set(body);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					JsonObject it = el.getAsJsonObject();
					String id = it.get("id").getAsString();
					String masked = it.get("text").getAsString();
					String num = masked.contains("⟦n0⟧") ? "⟦n0⟧" : "150%";
					// Первый ответ ломает закрывающий маркер, второй — правильный.
					tr.addProperty(id, n == 1
							? "⟦s0⟧Наносит ⟦/s0⟧⟦s1⟧" + num + " урона"
							: "⟦s0⟧Наносит ⟦/s0⟧⟦s1⟧" + num + " урона⟦/s1⟧");
				}
				JsonObject root = new JsonObject();
				JsonObject msg = new JsonObject();
				msg.addProperty("role", "assistant");
				msg.addProperty("content", "{\"translations\":" + tr + "}");
				JsonArray choices = new JsonArray();
				JsonObject ch = new JsonObject();
				ch.add("message", msg);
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
			store = new TranslationStore(dir.resolve("m.db"), dir.resolve("native"));
			svc = new TranslationService(new BaseData(), store, cfg, new LlmClient(cfg, () -> "k"));
			CountDownLatch latch = new CountDownLatch(1);
			List<TranslationService.Event> events = new ArrayList<>();
			svc.setListener(ev -> { synchronized (events) { events.add(ev); } latch.countDown(); });
			String styled = "⟦s0⟧Deal ⟦/s0⟧⟦s1⟧+150% Damage⟦/s1⟧";
			var first = svc.translateBatch(List.of(new TranslationService.Query(
					TranslationKind.LORE_LINE, "Deal +150% Damage", null, styled)), "", "tooltip", null);
			assertTrue(first.get(0).pending());
			assertTrue(latch.await(10, TimeUnit.SECONDS), "ответ нейросети; lastError=" + svc.lastError());
			assertEquals(2, requests.get(), "сломанная разметка должна вызвать один повтор");
			assertTrue(lastRequest.get().contains("⟦s0⟧") && lastRequest.get().contains("⟦/s0⟧"),
					"в LLM уходят стилевые маркеры");
			assertTrue(lastRequest.get().contains("⟦n0⟧"), "число замаскировано");
			String expected = "⟦s0⟧Наносит ⟦/s0⟧⟦s1⟧+150% урона⟦/s1⟧";
			synchronized (events) {
				assertEquals(1, events.size());
				assertEquals(expected, events.get(0).translation());
			}
			var again = svc.translateBatch(List.of(new TranslationService.Query(
					TranslationKind.LORE_LINE, "Deal +150% Damage", null, styled)), "", "tooltip", null);
			assertEquals(TranslationService.Origin.LLM, again.get(0).origin());
			assertEquals(expected, again.get(0).text());
			assertEquals(2, requests.get(), "готовый размеченный перевод берётся из кэша");
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
