package ru.skytranslate.core.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.skytranslate.core.cache.TranslationStore;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.llm.LlmClient;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Регрессия: полупереведённая способность («Take … from эндер-мобов») приводит к одному ретраю. */
class LeftoverEnglishRetryTest {
	@Test
	void retriesOnceWhenEnglishWordsRemainInAbility(@TempDir Path dir) throws Exception {
		AtomicInteger requests = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		List<String> systemPrompts = new CopyOnWriteArrayList<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				int n = requests.incrementAndGet();
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				systemPrompts.add(req.getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString());
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					JsonObject it = el.getAsJsonObject();
					String text = it.get("text").getAsString();
					String ph = text.contains("⟦n0⟧") ? "⟦n0⟧" : "29.4%";
					tr.addProperty(it.get("id").getAsString(), n == 1
							? "Take " + ph + " less damage from эндер-мобов"
							: "Получаемый урон от эндер-мобов снижается на " + ph);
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
			store = new TranslationStore(dir.resolve("n.db"), dir.resolve("native"));
			svc = new TranslationService(new ru.skytranslate.core.data.BaseData(), store, cfg, new LlmClient(cfg, () -> "k"));
			AtomicReference<String> result = new AtomicReference<>();
			svc.setListener(ev -> { result.set(ev.translation()); done.countDown(); });
			var r = svc.translate(TranslationKind.ABILITY, "Take 29.4% less damage from Ender mobs");
			assertTrue(r.pending());
			assertTrue(done.await(10, TimeUnit.SECONDS), "должен прийти перевод; lastError=" + svc.lastError());
			assertEquals(2, requests.get(), "полуперевод должен вызывать ровно один ретрай");
			assertEquals("Получаемый урон от эндер-мобов снижается на 29.4%", result.get());
			assertTrue(systemPrompts.size() >= 2 && systemPrompts.get(1).contains("остались английские слова"),
					"в ретрае модель получает список оставшихся английских слов: " + systemPrompts);
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
