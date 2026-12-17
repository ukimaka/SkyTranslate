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
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TermRetryTest {
	@Test
	void retriesOnceWhenRequiredTermIsReplacedBySynonym(@TempDir Path dir) throws Exception {
		BaseData base = new BaseData();
		base.pretranslatedTerms = List.of(Map.entry("hyperion", "Гиперион"));
		Config cfg = new Config();
		cfg.llmEnabled = true;
		AtomicInteger calls = new AtomicInteger();
		AtomicReference<String> secondSystem = new AtomicReference<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				int n = calls.incrementAndGet();
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String sys = req.getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString();
				if (n == 2) secondSystem.set(sys);
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					JsonObject it = el.getAsJsonObject();
					tr.addProperty(it.get("id").getAsString(), n == 1 ? "Меч помогает" : "Гиперион помогает");
				}
				JsonObject root = new JsonObject();
				JsonObject msg = new JsonObject();
				msg.addProperty("role", "assistant");
				msg.addProperty("content", "{\"translations\":" + tr + "}");
				JsonArray choices = new JsonArray();
				JsonObject ch = new JsonObject(); ch.add("message", msg); choices.add(ch); root.add("choices", choices);
				JsonObject usage = new JsonObject(); usage.addProperty("prompt_tokens", 10); usage.addProperty("completion_tokens", 5); root.add("usage", usage);
				byte[] out = root.toString().getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, out.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(out); }
			} catch (Throwable t) {
				t.printStackTrace();
				try { ex.sendResponseHeaders(500, -1); } catch (Exception ignored) { }
			}
		});
		server.start();
		TranslationStore store = null;
		TranslationService svc = null;
		try {
			cfg.providers.active = "custom";
			cfg.providers.custom.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			cfg.providers.custom.model = "test-model";
			store = new TranslationStore(dir.resolve("skytranslate.db"), dir.resolve("native"));
			svc = new TranslationService(base, store, cfg, new LlmClient(cfg, () -> "test-key"));
			CountDownLatch latch = new CountDownLatch(1);
			svc.setListener(ev -> latch.countDown());
			svc.translate(TranslationKind.CHAT_SYSTEM, "Hyperion helps");
			assertTrue(latch.await(10, TimeUnit.SECONDS), "retry should finish; lastError=" + svc.lastError());
			assertEquals(2, calls.get(), "должен быть ровно один повтор");
			assertNotNull(secondSystem.get());
			assertTrue(secondSystem.get().toLowerCase(java.util.Locale.ROOT).contains("hyperion => гиперион"), "в промпте должен быть термин запроса");
			assertTrue(secondSystem.get().contains("не использованы обязательные термины"), "повторный промпт должен требовать термин");
			var got = svc.translate(TranslationKind.CHAT_SYSTEM, "Hyperion helps");
			assertEquals("Гиперион помогает", got.text());
			assertEquals(TranslationService.Origin.LLM, got.origin());
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
