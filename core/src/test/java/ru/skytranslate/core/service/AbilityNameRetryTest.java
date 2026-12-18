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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Регрессия «Тяга моба» vs «Сильное притяжение»: если модель подменила термин способности
 * статом, выполняется один повтор с указанием названия способности; после повтора берётся
 * «Притяжение моба…».
 */
class AbilityNameRetryTest {
	private static BaseData base() {
		for (Path p : new Path[]{Path.of("data_snapshot"), Path.of("../data_snapshot"), Path.of("../../data_snapshot")}) {
			if (Files.isDirectory(p.resolve("items_by_category"))) return BaseLoader.loadDirectory(p);
		}
		throw new IllegalStateException("data_snapshot not found");
	}

	@Test
	void retriesOnceWhenAbilityNameTermIsReplacedByStat(@TempDir Path dir) throws Exception {
		BaseData b = base();
		AtomicInteger requests = new AtomicInteger();
		CountDownLatch done = new CountDownLatch(1);
		AtomicReference<String> result = new AtomicReference<>();
		CopyOnWriteArrayList<String> systems = new CopyOnWriteArrayList<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				int n = requests.incrementAndGet();
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				systems.add(req.getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString());
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					JsonObject it = el.getAsJsonObject();
					tr.addProperty(it.get("id").getAsString(), n == 1
							? "Тяга моба умножает получаемый им урон в 2 раза и не даёт ему летать."
							: "Притяжение моба умножает получаемый им урон в 2 раза и не даёт ему летать.");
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
			store = new TranslationStore(dir.resolve("a.db"), dir.resolve("native"));
			svc = new TranslationService(b, store, cfg, new LlmClient(cfg, () -> "k"));
			svc.setListener(ev -> { result.set(ev.translation()); done.countDown(); });
			String ctx = "Hypixel SkyBlock item tooltip: Moody Grappleshot\nДругие строки предмета:\n"
					+ "Способность: Сильное притяжение ПКМ [оригинал: Ability: Big Pull RIGHT CLICK]\nEPIC";
			svc.translateBatch(java.util.List.of(new TranslationService.Query(TranslationKind.LORE_LINE,
					"Pulling a mob multiplies its damage taken by 2x and stops it from flying.")), ctx, "tooltip", null);
			assertTrue(done.await(10, TimeUnit.SECONDS), "mock LLM должен ответить; lastError=" + svc.lastError());
			assertEquals(2, requests.get(), "конфликт с названием способности вызывает ровно один повтор");
			assertEquals("Притяжение моба умножает получаемый им урон в 2 раза и не даёт ему летать.", result.get());
			assertTrue(systems.get(1).contains("описание способности должно использовать термин из её названия"), "в повторе есть требование названия способности");
			assertTrue(systems.get(1).contains("Притяжение моба") && systems.get(1).contains("Тяга моба"), "с примером из названия способности");
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
