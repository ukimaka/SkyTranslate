package ru.skytranslate.core.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CacheExchangeTest {
	@Test
	void exportImportPreservesUserAndAutoAndProtectsUser(@TempDir Path dir) throws Exception {
		Path db = dir.resolve("a.db");
		Path export = dir.resolve("cache.json");
		TranslationStore a = new TranslationStore(db, dir.resolve("native"));
		TranslationStore b = null;
		try {
			a.putLlm("lore_line|v2|hello", "lore_line", "Hello", "hello", "Привет", "ctx", "model", "h1");
			a.putUser("lore_line|hello", "lore_line", "Hello", "Здравствуй");
			a.putLlm("chat_system|v2|bye", "chat_system", "Bye", "bye", "Пока", "ctx", "model", "h2");
			assertEquals(3, a.exportCacheJson(export));
			assertTrue(Files.readString(export).contains("skytranslate-cache"));

			b = new TranslationStore(dir.resolve("b.db"), dir.resolve("native"));
			TranslationStore.ImportResult r1 = b.importCacheJson(export);
			assertEquals(1, r1.users(), "одна ручная правка");
			assertEquals(2, r1.autos(), "две auto-записи");
			assertEquals(0, r1.skipped());
			assertTrue(b.get("lore_line|hello").isUser());
			assertEquals("Здравствуй", b.get("lore_line|hello").translation());
			assertEquals("Привет", b.get("lore_line|v2|hello").translation());
			assertEquals("Пока", b.get("chat_system|v2|bye").translation());

			// auto-версия USER-записи не должна перекрывать существующую ручную правку.
			String json = Files.readString(export);
			json = json.replace("\"source\": \"USER\"", "\"source\": \"LLM\"");
			Path autoFile = dir.resolve("cache-auto.json");
			Files.writeString(autoFile, json, StandardCharsets.UTF_8);
			TranslationStore.ImportResult r2 = b.importCacheJson(autoFile);
			assertEquals(0, r2.users());
			assertEquals(1, r2.autos(), "одна auto без конфликта");
			assertEquals(2, r2.skipped(), "auto поверх USER пропущены для той же строки");
			assertTrue(b.get("lore_line|hello").isUser());
			assertEquals("Здравствуй", b.get("lore_line|hello").translation());

			// Удалили ручную правку — повторный импорт возвращает её.
			b.delete("lore_line|hello");
			assertNull(b.get("lore_line|hello"));
			TranslationStore.ImportResult r3 = b.importCacheJson(export);
			assertEquals(1, r3.users());
			assertTrue(b.get("lore_line|hello").isUser());
			assertEquals("Здравствуй", b.get("lore_line|hello").translation());
		} finally {
			if (b != null) b.close();
			a.close();
		}
	}

	@Test
	void importSkipsAutoWhenUserExistsAndBadEntries(@TempDir Path dir) throws Exception {
		TranslationStore s = new TranslationStore(dir.resolve("c.db"), dir.resolve("native"));
		try {
			s.putUser("lore_line|hello", "lore_line", "Hello", "Здравствуй");
			Path f = dir.resolve("imp.json");
			Files.writeString(f, "{\"entries\":[{\"cache_key\":\"lore_line|v2|hello\",\"kind\":\"lore_line\",\"source_text\":\"Hello\",\"translation\":\"Привет\",\"source\":\"LLM\"},{\"cache_key\":\"x\",\"kind\":\"x\",\"source_text\":\"X\",\"translation\":\"\",\"source\":\"LLM\"}]}", StandardCharsets.UTF_8);
			TranslationStore.ImportResult r = s.importCacheJson(f);
			assertEquals(0, r.autos());
			assertEquals(2, r.skipped());
			assertTrue(s.get("lore_line|hello").isUser());
			assertNull(s.get("lore_line|v2|hello"));
			Path bad = dir.resolve("bad.json");
			Files.writeString(bad, "{not json", StandardCharsets.UTF_8);
			var br = s.importCacheJson(bad);
			assertFalse(br.error().isBlank());
			assertEquals(0, br.autos());
		} finally {
			s.close();
		}
	}
}
