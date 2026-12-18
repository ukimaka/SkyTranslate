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
import ru.skytranslate.core.text.MaskedText;
import ru.skytranslate.core.text.TermPretranslator;
import ru.skytranslate.core.text.TextMasker;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Предперевод ручных терминов внутри английских строк: модель получает уже русские фрагменты,
 * не переводит их повторно, а числа/плейсхолдеры и кэш остаются корректными.
 */
class PretranslationTest {
	private static BaseData base() {
		for (Path p : new Path[]{Path.of("data_snapshot"), Path.of("../data_snapshot"), Path.of("../../data_snapshot")}) {
			if (Files.isDirectory(p.resolve("items_by_category"))) return BaseLoader.loadDirectory(p);
		}
		throw new IllegalStateException("data_snapshot not found");
	}

	@Test
	void knownTermsAreReplacedBeforeLlmAndMaskingIsUnchanged() {
		BaseData b = base();
		String src = "Gain +45☯ Combat Wisdom against Endermen.";
		String pre = TermPretranslator.apply(b, src);
		assertTrue(pre.contains("обучаемости бою"), "термин из базы подставляется сразу в родительном падеже после +45: " + pre);
		assertFalse(pre.contains("Combat Wisdom"), "английский термин не должен остаться: " + pre);
		assertTrue(pre.contains("against Endermen"), "остальной текст не трогаем: " + pre);
		MaskedText before = TextMasker.mask(src, b, false);
		MaskedText after = TextMasker.mask(pre, b, false);
		assertEquals(before.values(), after.values(), "числа и KEEP-плейсхолдеры должны совпасть");

		String dmg = TermPretranslator.apply(b, "Deal +300% damage to Endermen.");
		assertTrue(dmg.contains("урона"), "после +300% damage → урона (родительный): " + dmg);
		assertTrue(TermPretranslator.apply(b, "Mining Speed: +250").startsWith("Скорость добычи"), "заголовок стата — именительный");
		assertTrue(TermPretranslator.apply(b, "Grants +250%  Mining Speed for 15s.").contains("скорости добычи"), "после +250% — родительный");
		assertEquals("Ability: Mining Speed Boost RIGHT CLICK", TermPretranslator.apply(b, "Ability: Mining Speed Boost RIGHT CLICK"),
				"составное название способности не разрезаем: его переводит модель, а падеж проверит пост-коррекция");
		assertTrue(TermPretranslator.apply(b, "Increases  Mining Speed with part installed.").contains("скорость добычи"), "после Increases — винительный");
		assertEquals(TextMasker.mask("Deal +300% damage to Endermen.", b, false).values(), TextMasker.mask(dmg, b, false).values());
	}

	@Test
	void serviceSendsPretranslatedFragmentsAndRestoresCache(@TempDir Path dir) throws Exception {
		BaseData b = base();
		AtomicReference<String> lastUser = new AtomicReference<>("");
		AtomicInteger requests = new AtomicInteger();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			try {
				requests.incrementAndGet();
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				lastUser.set(user);
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					JsonObject item = el.getAsJsonObject();
					String id = item.get("id").getAsString();
					String text = item.get("text").getAsString();
					List<String> ph = new ArrayList<>();
					Matcher m = Pattern.compile("⟦[nkt]\\d+⟧").matcher(text);
					while (m.find()) ph.add(m.group());
					String out;
					if (text.contains("обучаемости бою") || text.contains("Обучаемость бою")) {
						// Намеренно оставляем именительный, чтобы проверить детерминированную пост-коррекцию.
						out = "Получи " + String.join(" ", ph) + "☯ Обучаемость бою против Странников Края.";
					} else if (text.contains("урона") || text.contains("урон")) {
						out = "Наносит " + String.join(" ", ph) + " урона Странникам Края.";
					} else {
						out = "Перевод: " + text;
					}
					tr.addProperty(id, out);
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
			store = new TranslationStore(dir.resolve("p.db"), dir.resolve("native"));
			svc = new TranslationService(b, store, cfg, new LlmClient(cfg, () -> "k"));
			CountDownLatch[] latch = {new CountDownLatch(1)};
			svc.setListener(ev -> { if (ev.kind() == TranslationKind.LORE_LINE && latch[0] != null) latch[0].countDown(); });

			String src1 = "Gain +45☯ Combat Wisdom against Endermen.";
			var r1 = svc.translate(TranslationKind.LORE_LINE, src1);
			assertTrue(r1.pending(), "первый вызов ставит строку в очередь");
			assertTrue(latch[0].await(10, TimeUnit.SECONDS), "ответ нейросети; lastError=" + svc.lastError());
			String sent = lastUser.get();
			assertTrue(sent.contains("обучаемости бою"), "в нейросеть уходит русский термин сразу в родительном падеже: " + sent);
			assertFalse(sent.contains("Combat Wisdom"), "английский термин не должен отправляться повторно: " + sent);
			// Второй вызов берёт готовый перевод из кэша (без нового запроса) и корректно восстанавливает число 45.
			int reqAfterFirst = requests.get();
			var r2 = svc.translate(TranslationKind.LORE_LINE, src1);
			assertEquals(TranslationService.Origin.LLM, r2.origin());
			assertEquals("Получи +45☯ обучаемости бою против Странников Края.", r2.text(), "пост-коррекция исправляет именительный падеж, даже если модель его оставила");
			assertEquals(reqAfterFirst, requests.get(), "повторный показ не должен слать новый запрос");

			// Строка с числом/процентом: предперевод damage → урон, плейсхолдер +300% восстанавливается.
			String src2 = "Deal +300% damage to Endermen.";
			latch[0] = new CountDownLatch(1);
			var p2 = svc.translate(TranslationKind.LORE_LINE, src2);
			assertTrue(p2.pending());
			assertTrue(latch[0].await(10, TimeUnit.SECONDS), "ответ нейросети для второй строки");
			String sent2 = lastUser.get();
			assertTrue(sent2.contains("урона"), "damage предпереведён в родительном: " + sent2);
			assertTrue(sent2.contains("⟦n0⟧"), "большое число/процент остаётся плейсхолдером: " + sent2);
			var r3 = svc.translate(TranslationKind.LORE_LINE, src2);
			assertEquals(TranslationService.Origin.LLM, r3.origin());
			assertEquals("Наносит +300% урона Странникам Края.", r3.text(), "плейсхолдер должен восстановиться в +300%");
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}
}
