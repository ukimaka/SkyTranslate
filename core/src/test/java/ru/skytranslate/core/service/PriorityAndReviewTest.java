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

import static org.junit.jupiter.api.Assertions.*;

class PriorityAndReviewTest {
	private static ItemEntry entry(String id, String name, String ru, TranslationStatus nameStatus) {
		return new ItemEntry(id, "", name, ru, "item", "swords", "", "swords.csv", "", "", "", nameStatus, TranslationStatus.TODO, "");
	}

	private static BaseData base() {
		BaseData b = new BaseData();
		ItemEntry keeper = entry("KEEPER", "Keeper", "", TranslationStatus.KEEP);
		ItemEntry review = entry("REVIEW", "Review Item", "Проверочный предмет", TranslationStatus.REVIEW);
		ItemEntry manual = entry("MANUAL", "Manual Item", "Ручной предмет", TranslationStatus.MANUAL);
		for (ItemEntry e : new ItemEntry[]{keeper, review, manual}) {
			b.byName.put(e.nameEn.toLowerCase(), e);
			b.itemsByName.put(e.nameEn.toLowerCase(), e);
			b.byId.put(e.id, e);
		}
		return b;
	}

	@Test
	void reviewHiddenByDefaultAndKeepNeedsForceOrLlmOff(@TempDir Path dir) throws Exception {
		Config cfg = new Config();
		cfg.llmEnabled = false; // без LLM: REVIEW скрыт, KEEP остаётся оригиналом, ручное — ручным
		TranslationStore store = null;
		TranslationService svc = null;
		try {
			store = new TranslationStore(dir.resolve("p.db"), dir.resolve("native"));
			svc = new TranslationService(base(), store, cfg, new LlmClient(cfg, () -> ""));
			var rev = svc.translate(TranslationKind.ITEM_NAME, "Review Item");
			assertEquals("Review Item", rev.text(), "REVIEW скрыт по умолчанию");
			assertEquals(TranslationService.Origin.ORIGINAL, rev.origin());
			var keep = svc.translate(TranslationKind.ITEM_NAME, "Keeper");
			assertEquals("Keeper", keep.text(), "KEEP остаётся оригиналом");
			var man = svc.translate(TranslationKind.ITEM_NAME, "Manual Item");
			assertEquals("Ручной предмет", man.text());
			assertEquals(TranslationService.Origin.BASE, man.origin());
			cfg.showReview = true;
			var shown = svc.translate(TranslationKind.ITEM_NAME, "Review Item");
			assertEquals("Проверочный предмет", shown.text(), "showReview показывает REVIEW");
			assertEquals(TranslationService.Origin.BASE, shown.origin());
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
		}
	}

	@Test
	void keepStaysOriginalAndManualWinsEvenWhenLlmEnabled(@TempDir Path dir) throws Exception {
		Config cfg = new Config();
		cfg.llmEnabled = true;
		cfg.forceLlmEverything = true; // устаревшее поле: больше не обходит KEEP и не влияет на ручные
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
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
		TranslationStore store = null;
		TranslationService svc = null;
		try {
			cfg.providers.active = "custom";
			cfg.providers.custom.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			cfg.providers.custom.model = "test-model";
			store = new TranslationStore(dir.resolve("f.db"), dir.resolve("native"));
			svc = new TranslationService(base(), store, cfg, new LlmClient(cfg, () -> "test-key"));
			// KEEP — осознанный отказ от перевода: LLM его не трогает, даже если включён и forceLlmEverything=true.
			var keep = svc.translate(TranslationKind.ITEM_NAME, "Keeper");
			assertEquals("Keeper", keep.text());
			assertEquals(TranslationService.Origin.ORIGINAL, keep.origin());
			assertFalse(keep.pending());

			// Ручной перевод базы остаётся ручным.
			var man = svc.translate(TranslationKind.ITEM_NAME, "Manual Item");
			assertEquals("Ручной предмет", man.text());
			assertEquals(TranslationService.Origin.BASE, man.origin());

			// Ручная правка пользователя важнее нейросети.
			assertTrue(svc.saveUser(TranslationKind.ITEM_NAME, "Manual Item", "Правка пользователя"));
			var user = svc.translate(TranslationKind.ITEM_NAME, "Manual Item");
			assertEquals("Правка пользователя", user.text());
			assertEquals(TranslationService.Origin.USER, user.origin());

			// Незнакомая строка уходит в нейросеть и переводится (проверяем, что стенд вообще работает).
			CountDownLatch latch = new CountDownLatch(1);
			svc.setListener(ev -> { if (ev.kind() == TranslationKind.CHAT_SYSTEM) latch.countDown(); });
			var unknown = svc.translate(TranslationKind.CHAT_SYSTEM, "Unknown system line");
			assertTrue(latch.await(10, TimeUnit.SECONDS), "ответ нейросети; lastError=" + svc.lastError());
			var unknown2 = svc.translate(TranslationKind.CHAT_SYSTEM, "Unknown system line");
			assertEquals("Перевод нейросети", unknown2.text(), "lastError=" + svc.lastError());
			assertEquals(TranslationService.Origin.LLM, unknown2.origin());
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}

}
