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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MockLlmServiceTest {
	@Test
	void batchFallbackThenCacheAndUserOverride(@TempDir Path dir) throws Exception {
		// Сначала снапшот из репозитория (воспроизводимо в чистом клоне), затем рабочая копия владельца.
		Path dataDir = Path.of("../data_snapshot").toAbsolutePath().normalize();
		if (!Files.isDirectory(dataDir)) dataDir = Path.of("../SkyTranslate/data").toAbsolutePath().normalize();
		if (!Files.isDirectory(dataDir)) dataDir = Path.of("/home/baka/SkyTranslate/data");
		org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(dataDir));
		BaseData base = BaseLoader.loadDirectory(dataDir);
		Config cfg = new Config();
		cfg.llmEnabled = true;
		AtomicReference<String> requestBody = new AtomicReference<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				requestBody.set(body);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					JsonObject it = el.getAsJsonObject();
					String text = it.get("text").getAsString();
					switch (it.get("kind").getAsString()) {
						case "item_name" -> tr.addProperty(it.get("id").getAsString(), "Тестовый предмет");
						case "chat_system" -> tr.addProperty(it.get("id").getAsString(), "Получено ⟦n0⟧ монет");
						default -> tr.addProperty(it.get("id").getAsString(), "Перевод: " + text);
					}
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
				usage.addProperty("prompt_tokens", 100);
				usage.addProperty("completion_tokens", 20);
				root.add("usage", usage);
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
			LlmClient llm = new LlmClient(cfg, () -> "test-key");
			svc = new TranslationService(base, store, cfg, llm);
			CountDownLatch latch = new CountDownLatch(1);
			List<TranslationService.Event> events = new ArrayList<>();
			svc.setListener(ev -> { synchronized (events) { events.add(ev); } latch.countDown(); });

			var pending = svc.translate(TranslationKind.ITEM_NAME, "Some Unknown Item");
			assertTrue(pending.pending());
			assertEquals(TranslationService.Origin.PENDING, pending.origin());
			assertTrue(latch.await(10, TimeUnit.SECONDS), "llm response; lastError=" + svc.lastError());
			synchronized (events) {
				assertEquals(1, events.size());
				assertEquals("Тестовый предмет", events.get(0).translation());
			}
			var cached = svc.translate(TranslationKind.ITEM_NAME, "Some Unknown Item");
			assertEquals("Тестовый предмет", cached.text());
			assertEquals(TranslationService.Origin.LLM, cached.origin());

			assertTrue(svc.saveUser(TranslationKind.ITEM_NAME, "Some Unknown Item", "Ручной предмет"));
			var user = svc.translate(TranslationKind.ITEM_NAME, "Some Unknown Item");
			assertEquals("Ручной предмет", user.text());
			assertEquals(TranslationService.Origin.USER, user.origin());

			var baseRu = svc.translate(TranslationKind.ITEM_NAME, "Enchanted Diamond");
			assertEquals("Зачарованный алмаз", baseRu.text());
			assertEquals(TranslationService.Origin.BASE, baseRu.origin());

			var n1 = svc.translate(TranslationKind.CHAT_SYSTEM, "You received 150 Coins");
			long deadline = System.currentTimeMillis() + 10_000;
			while (n1.pending() && System.currentTimeMillis() < deadline) {
				Thread.sleep(50);
				n1 = svc.translate(TranslationKind.CHAT_SYSTEM, "You received 150 Coins");
			}
			assertEquals("Получено 150 монет", n1.text());
			assertEquals(TranslationService.Origin.LLM, n1.origin());
			var n2 = svc.translate(TranslationKind.CHAT_SYSTEM, "You received 123 Coins");
			assertEquals("Получено 123 монет", n2.text());
			assertEquals(TranslationService.Origin.LLM, n2.origin());
			assertNotNull(requestBody.get());
			assertTrue(requestBody.get().contains("⟦n0⟧"), "numbers must be masked before sending");
			assertFalse(requestBody.get().contains("You received 150 Coins"), "large number must be masked before sending");
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
