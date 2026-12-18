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
import ru.skytranslate.core.data.GlossaryTerm;
import ru.skytranslate.core.llm.LlmClient;
import ru.skytranslate.core.prompt.LlmPrompt;
import ru.skytranslate.core.text.TermHint;
import ru.skytranslate.core.text.TextMasker;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CostOptimizationTest {
	@Test
	void dynamicSurfacesMaskSmallNumbersSoTimersHitCache(@TempDir Path dir) throws Exception {
		BaseData b = new BaseData();
		assertEquals("Lobby: ⟦n0⟧", TextMasker.mask("Lobby: 1", b, false).masked);
		assertEquals("Лобби: 1", TextMasker.mask("Lobby: 1", b, false).restore("Лобби: ⟦n0⟧"));
		assertEquals("Lobby: 1", TextMasker.mask("Lobby: 1", b, true).masked);

		AtomicInteger requests = new AtomicInteger();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", ex -> {
			requests.incrementAndGet();
			try {
				String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				JsonObject req = JsonParser.parseString(body).getAsJsonObject();
				String user = req.getAsJsonArray("messages").get(1).getAsJsonObject().get("content").getAsString();
				JsonObject u = JsonParser.parseString(user).getAsJsonObject();
				JsonObject tr = new JsonObject();
				for (var el : u.getAsJsonArray("items")) {
					String id = el.getAsJsonObject().get("id").getAsString();
					String masked = el.getAsJsonObject().get("text").getAsString();
					String out = masked.replace("Sale ends in", "Акция закончится через").replace(" seconds", " секунд");
					tr.addProperty(id, out);
				}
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
		Config cfg = new Config();
		cfg.llmEnabled = true;
		cfg.providers.active = "custom";
			cfg.providers.custom.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			cfg.providers.custom.model = "test-model";
		TranslationStore store = null;
		TranslationService svc = null;
		try {
			store = new TranslationStore(dir.resolve("c.db"), dir.resolve("native"));
			svc = new TranslationService(b, store, cfg, new LlmClient(cfg, () -> "test-key"));
			var r1 = svc.translate(TranslationKind.BOSS_BAR, "Sale ends in 5 seconds");
			long deadline = System.currentTimeMillis() + 10_000;
			while (r1.pending() && System.currentTimeMillis() < deadline) {
				Thread.sleep(40);
				r1 = svc.translate(TranslationKind.BOSS_BAR, "Sale ends in 5 seconds");
			}
			assertEquals("Акция закончится через 5 секунд", r1.text());
			assertEquals(1, requests.get());
			// Таймер изменился на 6 — должен сработать тот же кэш, без нового запроса.
			var r2 = svc.translate(TranslationKind.BOSS_BAR, "Sale ends in 6 seconds");
			assertEquals("Акция закончится через 6 секунд", r2.text());
			assertEquals(TranslationService.Origin.LLM, r2.origin());
			assertEquals(1, requests.get(), "смена числа в таймере не должна вызывать новый LLM-запрос");
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
			server.stop(0);
		}
	}

	@Test
	void triviaAndRussianAreNotSentToLlm(@TempDir Path dir) throws Exception {
		Config cfg = new Config();
		cfg.llmEnabled = true;
		TranslationStore store = null;
		TranslationService svc = null;
		try {
			store = new TranslationStore(dir.resolve("s.db"), dir.resolve("native"));
			svc = new TranslationService(new BaseData(), store, cfg, new LlmClient(cfg, () -> ""));
			assertEquals("Уже по-русски", svc.translate(TranslationKind.LORE_LINE, "Уже по-русски").text());
			assertEquals("12345", svc.translate(TranslationKind.ITEM_NAME, "12345").text());
			assertEquals("IV", svc.translate(TranslationKind.ENCHANTMENT, "IV").text());
			assertEquals("✦✦✦", svc.translate(TranslationKind.LORE_LINE, "✦✦✦").text());
			assertEquals(0L, store.usageToday()[0]);
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
		}
	}

	@Test
	void systemPromptNoLongerShipsWholeGlossary() {
		BaseData b = new BaseData();
		b.glossary.add(new GlossaryTerm("Magic Find", "Магическое везение", "APPROVED", false, ""));
		b.glossary.add(new GlossaryTerm("Pursuit", "Неуловимость", "APPROVED", false, ""));
		b.glossary.add(new GlossaryTerm("Kuudra", "Кудра", "APPROVED", false, ""));
		b.glossary.add(new GlossaryTerm("Dragon", "Дракон", "APPROVED", false, ""));
		b.rebuildTermIndex();
		String withoutHints = LlmPrompt.systemPrompt(b);
		assertFalse(withoutHints.contains("Глоссарий"), "полный глоссарий не должен уходить в каждый запрос");
		assertFalse(withoutHints.contains("Магическое везение"));
		// Осознанно не ужимаем промпт в ущерб качеству: правила падежей и названий способностей
		// занимают место, но именно они дают грамотные «Обучаемости бою» / «Скорости добычи».
		assertTrue(withoutHints.length() < 8000, "системный промпт не должен разрастаться бесконечно: " + withoutHints.length());
		assertTrue(withoutHints.contains("⟦sN⟧") && withoutHints.contains("⟦/sN⟧"), "правила стилевой разметки на месте");
		assertTrue(withoutHints.length() > 2800, "правила падежей и способностей не вырезаны ради экономии: " + withoutHints.length());
		var hints = b.findTermHints("Use Magic Find near Kuudra's Dragons");
		assertTrue(hints.stream().anyMatch(h -> h.en().equals("magic find")), "термин должен попасть в подсказки: " + hints);
		assertTrue(hints.stream().anyMatch(h -> h.en().equals("kuudra")), "притяжательное Kuudra's должно находиться: " + hints);
		assertTrue(hints.stream().anyMatch(h -> h.en().equals("dragon")), "множественное Dragons должно находиться: " + hints);
		// "End" не должен ложно срабатывать на "Ends in:", а /stats — на команду.
		assertTrue(b.findTermHints("Ends in: 2h 58m 11s").stream().noneMatch(h -> h.en().equals("end")), "Ends in не должен давать термин End");
		b.glossary.add(new GlossaryTerm("Stats", "Статистика", "APPROVED", false, ""));
		b.rebuildTermIndex();
		assertTrue(b.findTermHints("Also accessible via /stats").stream().noneMatch(h -> h.en().equals("stats")), "команда /stats не должна давать термин stats");
		assertTrue(b.findTermHints("Gains more stats").stream().anyMatch(h -> h.en().equals("stats")), "обычное слово stats должно давать подсказку");
		// Ретрай только для строгих терминов.
		assertFalse(TranslationService.retryWorthy(java.util.List.of(new TermHint("stats", "Статистика"), new TermHint("end", "Край"))));
		assertTrue(TranslationService.retryWorthy(java.util.List.of(new TermHint("hyperion", "Гиперион"))));
		assertTrue(TranslationService.retryWorthy(java.util.List.of(new TermHint("magic find", "Магическое везение"))));
		String withHints = LlmPrompt.systemPrompt(b, hints);
		assertTrue(withHints.contains("magic find => Магическое везение"), withHints);
	}

	@Test
	void promptExplainsMoodPrepositionsAndPercentages() {
		String full = LlmPrompt.systemPrompt(new BaseData());
		assertTrue(full.contains("3-м лице"), "описания бонусов — в 3-м лице, а не императивом");
		assertTrue(full.contains("умножает") && full.contains("умножь"), "пример грамматического наклонения");
		assertFalse(full.contains("безлично или императивом"), "старая формулировка, разрешавшая «Умножь», убрана");
		assertTrue(full.contains("наковальн") && full.contains("на 30%") && full.contains("не «в 30%»"),
				"правила «в/на» и процентов должны быть в промпте");
		assertTrue(full.contains("просто и понятно") && full.contains("развёртываемый") && full.contains("рысканье"),
				"запрет заумных слов и канцеляризмов");
		assertTrue(full.contains("согласуй их падеж") && full.contains("Удачи охотника"),
				"предпереведённые термины можно склонять по контексту");
		assertTrue(full.contains("Падежи, род и склонение") && full.contains("перековк")
				&& full.contains("Статистика") && full.contains("Обучаемость бою")
				&& full.contains("Свирепости") && full.contains("Усиление от редкости")
				&& full.contains("При поимке") && full.contains("дательный падеж")
				&& full.contains("крит. урона"), "развёрнутые правила падежей на месте: " + full.length());
		assertTrue(full.contains("Название способности") && full.contains("Притяжение моба") && full.contains("Тяга моба")
				&& full.contains("[оригинал: Ability"), "название способности — ориентир для описания");
		String deep = ru.skytranslate.core.prompt.DeepPrompt.system();
		assertTrue(deep.contains("3-м лице") && deep.contains("наковальн") && deep.contains("на 30%"));
		assertTrue(deep.contains("просто и понятно") && deep.contains("рысканье") && deep.contains("развёртываемый"));
		assertTrue(deep.contains("согласованы") && deep.contains("Уже принятый перевод названия")
				&& deep.contains("Не оставляй в ПЕРЕВОДЕ английские"), "согласованность названия и терминов в глубоком переводе");
		assertTrue(deep.contains("Падежи, род и склонение") && deep.contains("перековк") && deep.contains("Притяжение моба")
				&& deep.contains("Тяга моба") && deep.contains("дательный падеж"), "глубокий промпт тоже требует падежи и название способности");
		String hint = ru.skytranslate.core.prompt.DeepPrompt.user("Plasmaflux Power Orb", java.util.List.of("Orb Buff: Plasmaflux"), "", java.util.List.of(), "Сфера силы плазменного потока");
		assertTrue(hint.contains("Уже принятый перевод названия: Сфера силы плазменного потока"), hint);
		String good = "ПЕРЕВОД:\nСфера силы плазменного потока\nСпособность: Активировать ПКМ\n\nТЕРМИНЫ:\n- Power Orb — Сфера силы плазменного потока\n";
		assertTrue(ru.skytranslate.core.prompt.DeepPrompt.acceptedNameUsed(good, "Сфера силы плазменного потока"));
		String bad = "ПЕРЕВОД:\nСфера силы Plasmaflux\nСпособность: Активировать ПКМ\n\nТЕРМИНЫ:\n- Power Orb — Сфера силы\n";
		assertFalse(ru.skytranslate.core.prompt.DeepPrompt.acceptedNameUsed(bad, "Сфера силы плазменного потока"));
		assertTrue(ru.skytranslate.core.prompt.DeepPrompt.acceptedNameUsed(bad, ""));
	}

	@Test
	void compactPromptIsMuchShorterForShortLabels() {
		BaseData b = new BaseData();
		b.glossary.add(new GlossaryTerm("Magic Find", "Магическое везение", "APPROVED", false, ""));
		b.rebuildTermIndex();
		var hints = b.findTermHints("Magic Find");
		String full = LlmPrompt.systemPrompt(b, hints);
		String compact = LlmPrompt.systemPromptCompact(hints);
		assertTrue(compact.length() < full.length() - 800, "компактный промпт должен быть заметно короче: " + compact.length() + " vs " + full.length());
		assertTrue(compact.contains("JSON"), "формат ответа должен остаться");
		assertTrue(compact.contains("magic find => Магическое везение"), "термины должны передаваться и в компактном промпте");
		assertFalse(compact.contains("Глоссарий"));
		assertTrue(TranslationService.compactKind(TranslationKind.ITEM_NAME));
		assertTrue(TranslationService.compactKind(TranslationKind.MOB_NAME));
		assertTrue(TranslationService.compactKind(TranslationKind.MENU_TITLE));
		assertFalse(TranslationService.compactKind(TranslationKind.LORE_LINE));
		assertFalse(TranslationService.compactKind(TranslationKind.CHAT_SYSTEM));
	}

	@Test
	void chatPromptIsShorterThanFullButKeepsRules() {
		BaseData b = new BaseData();
		b.glossary.add(new GlossaryTerm("Magic Find", "Магическое везение", "APPROVED", false, ""));
		b.rebuildTermIndex();
		var hints = b.findTermHints("Magic Find");
		String full = LlmPrompt.systemPrompt(b, hints);
		String chat = LlmPrompt.systemPromptChat(hints);
		assertTrue(chat.length() < full.length() - 500, "чат-промпт должен быть короче полного: " + chat.length() + " vs " + full.length());
		assertTrue(chat.contains("JSON"));
		assertTrue(chat.contains("magic find => Магическое везение"));
		assertTrue(chat.contains("ты"));
		assertFalse(chat.contains("Глоссарий"));
	}
}
