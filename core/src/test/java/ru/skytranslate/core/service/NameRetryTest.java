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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Если модель оставила название предмета на английском, сервис один раз просит перевести его заново. */
class NameRetryTest {
	@Test
	void retriesOnceWhenItemNameStaysEnglish(@TempDir Path dir) throws Exception {
		AtomicInteger requests = new AtomicInteger();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				int n = requests.incrementAndGet();
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					JsonObject item = el.getAsJsonObject();
					String id = item.get("id").getAsString();
					String text = item.get("text").getAsString();
					// Первый ответ — «перевод», совпадающий с оригиналом; второй — настоящий русский.
					tr.addProperty(id, n == 1 ? text : "Абифон XIII Джейд");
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
			store = new TranslationStore(dir.resolve("n.db"), dir.resolve("native"));
			svc = new TranslationService(new BaseData(), store, cfg, new LlmClient(cfg, () -> "k"));
			CountDownLatch latch = new CountDownLatch(1);
			svc.setListener(ev -> { if (ev.kind() == TranslationKind.ITEM_NAME) latch.countDown(); });
			var first = svc.translate(TranslationKind.ITEM_NAME, "Abiphone XIII Jade");
			assertTrue(first.pending());
			assertTrue(latch.await(10, TimeUnit.SECONDS), "ответ нейросети; lastError=" + svc.lastError());
			assertEquals(2, requests.get(), "при английском «переводе» имени должен быть один повторный запрос");
			var again = svc.translate(TranslationKind.ITEM_NAME, "Abiphone XIII Jade");
			assertEquals(TranslationService.Origin.LLM, again.origin());
			assertEquals("Абифон XIII Джейд", again.text());
			assertEquals(2, requests.get(), "готовый перевод имени берётся из кэша");
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
