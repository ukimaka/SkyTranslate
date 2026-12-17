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
import ru.skytranslate.core.data.ItemEntry;
import ru.skytranslate.core.data.TranslationStatus;
import ru.skytranslate.core.llm.LlmClient;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Новые правила alpha.8: группы важнее ручных/кэша, нейросеть по умолчанию выключена. */
class TranslationSemanticsTest {
	private static BaseData base() {
		BaseData b = new BaseData();
		ItemEntry manual = new ItemEntry("MANUAL", "", "Manual Item", "Ручной предмет", "item", "swords", "", "swords.csv", "", "", "", TranslationStatus.MANUAL, TranslationStatus.TODO, "");
		b.byName.put("manual item", manual);
		b.itemsByName.put("manual item", manual);
		b.byId.put("MANUAL", manual);
		return b;
	}

	private static HttpServer server(AtomicInteger calls) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				calls.incrementAndGet();
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) tr.addProperty(el.getAsJsonObject().get("id").getAsString(), "Перевод нейросети");
				JsonObject root = new JsonObject();
				JsonObject msg = new JsonObject(); msg.addProperty("role", "assistant"); msg.addProperty("content", "{\"translations\":" + tr + "}");
				JsonArray choices = new JsonArray(); JsonObject ch = new JsonObject(); ch.add("message", msg); choices.add(ch); root.add("choices", choices);
				JsonObject usage = new JsonObject(); usage.addProperty("prompt_tokens", 10); usage.addProperty("completion_tokens", 5); root.add("usage", usage);
				byte[] out = root.toString().getBytes(StandardCharsets.UTF_8);
				ex.getResponseHeaders().add("Content-Type", "application/json");
				ex.sendResponseHeaders(200, out.length);
				try (OutputStream os = ex.getResponseBody()) { os.write(out); }
			} catch (Throwable t) { t.printStackTrace(); }
		});
		server.start();
		return server;
	}

	private static Config cfg(int port) {
		Config c = new Config();
		c.llmEnabled = true;
		c.providers.active = "custom";
		c.providers.custom.baseUrl = "http://127.0.0.1:" + port;
		c.providers.custom.model = "test-model";
		return c;
	}

	@Test
	void groupOffDisablesManualBaseUserAndCache(@TempDir Path dir) throws Exception {
		AtomicInteger calls = new AtomicInteger();
		HttpServer server = server(calls);
		TranslationStore store = null;
		TranslationService svc = null;
		try {
			Config c = cfg(server.getAddress().getPort());
			store = new TranslationStore(dir.resolve("g.db"), dir.resolve("native"));
			svc = new TranslationService(base(), store, c, new LlmClient(c, () -> "key"));
			CountDownLatch latch = new CountDownLatch(1);
			svc.setListener(ev -> { if (ev.kind() == TranslationKind.CHAT_SYSTEM) latch.countDown(); });

			// Ручной перевод базы виден при включённой группе.
			assertEquals("Ручной предмет", svc.translate(TranslationKind.ITEM_NAME, "Manual Item").text());
			// Ручная правка USER тоже.
			assertTrue(svc.saveUser(TranslationKind.ITEM_NAME, "Manual Item", "Правка пользователя"));
			assertEquals("Правка пользователя", svc.translate(TranslationKind.ITEM_NAME, "Manual Item").text());

			// Нейросеть переводит незнакомую строку и кладёт в кэш.
			var pending = svc.translate(TranslationKind.CHAT_SYSTEM, "Unknown system line");
			assertTrue(latch.await(10, TimeUnit.SECONDS), "ответ нейросети; lastError=" + svc.lastError());
			assertEquals("Перевод нейросети", svc.translate(TranslationKind.CHAT_SYSTEM, "Unknown system line").text());
			int callsAfterFirst = calls.get();
			assertTrue(callsAfterFirst >= 1);

			// Выключаем группу «Предметы» — отключаются и ручная база, и USER-правка.
			c.groups.itemNames = false;
			var baseOff = svc.translate(TranslationKind.ITEM_NAME, "Manual Item");
			assertEquals("Manual Item", baseOff.text(), "выключенная группа важнее ручной базы");
			assertEquals(TranslationService.Origin.ORIGINAL, baseOff.origin());
			var userOff = svc.translate(TranslationKind.ITEM_NAME, "Manual Item");
			assertEquals("Manual Item", userOff.text(), "выключенная группа важнее правки USER");
			assertEquals(TranslationService.Origin.ORIGINAL, userOff.origin());
			c.groups.itemNames = true;
			assertEquals("Правка пользователя", svc.translate(TranslationKind.ITEM_NAME, "Manual Item").text());

			// Выключаем группу «Системные сообщения» — кэш нейросети тоже не показывается.
			c.groups.systemMessages = false;
			var sysOff = svc.translate(TranslationKind.CHAT_SYSTEM, "Unknown system line");
			assertEquals("Unknown system line", sysOff.text());
			assertEquals(TranslationService.Origin.ORIGINAL, sysOff.origin());
			// Включили обратно — снова берётся кэш, нового запроса нет.
			c.groups.systemMessages = true;
			assertEquals("Перевод нейросети", svc.translate(TranslationKind.CHAT_SYSTEM, "Unknown system line").text());
			assertEquals(callsAfterFirst, calls.get(), "кэш не должен вызывать новый запрос");
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}

	@Test
	void neuralSwitchOffKeepsManualAndCacheButDoesNotCallLlm(@TempDir Path dir) throws Exception {
		AtomicInteger calls = new AtomicInteger();
		HttpServer server = server(calls);
		TranslationStore store = null;
		TranslationService svc = null;
		try {
			Config c = cfg(server.getAddress().getPort());
			store = new TranslationStore(dir.resolve("n.db"), dir.resolve("native"));
			svc = new TranslationService(base(), store, c, new LlmClient(c, () -> "key"));
			CountDownLatch latch = new CountDownLatch(1);
			svc.setListener(ev -> { if (ev.kind() == TranslationKind.CHAT_SYSTEM) latch.countDown(); });

			// Включена нейросеть: строка переводится и попадает в кэш.
			svc.translate(TranslationKind.CHAT_SYSTEM, "Unknown system line");
			assertTrue(latch.await(10, TimeUnit.SECONDS), "ответ нейросети");
			assertEquals("Перевод нейросети", svc.translate(TranslationKind.CHAT_SYSTEM, "Unknown system line").text());
			int callsWhenOn = calls.get();

			// Выключаем нейросетевой перевод: ручная база и сохранённый кэш остаются,
			// новых запросов к нейросети нет, незнакомая строка остаётся оригиналом.
			c.llmEnabled = false;
			assertEquals("Ручной предмет", svc.translate(TranslationKind.ITEM_NAME, "Manual Item").text());
			assertEquals(TranslationService.Origin.BASE, svc.translate(TranslationKind.ITEM_NAME, "Manual Item").origin());
			var cachedOff = svc.translate(TranslationKind.CHAT_SYSTEM, "Unknown system line");
			assertEquals("Перевод нейросети", cachedOff.text(), "сохранённый перевод из кэша показывается и при выключенной нейросети");
			assertEquals(TranslationService.Origin.LLM, cachedOff.origin());
			var fresh = svc.translate(TranslationKind.CHAT_SYSTEM, "Another unknown line");
			assertEquals("Another unknown line", fresh.text());
			assertFalse(fresh.pending(), "без нейросети не должно быть ожидающих запросов");
			Thread.sleep(300);
			assertEquals(callsWhenOn, calls.get(), "при выключенной нейросети новых запросов быть не должно");
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
