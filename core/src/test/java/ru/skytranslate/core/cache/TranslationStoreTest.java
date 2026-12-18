package ru.skytranslate.core.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class TranslationStoreTest {
	@Test
	void persistsAndPrioritizesUser(@TempDir Path dir) throws Exception {
		Path db = dir.resolve("skytranslate.db");
		TranslationStore s = new TranslationStore(db, dir.resolve("native"));
		assertTrue(s.putLlm("k1", "item_name", "Hyperion", "hyperion", "Гиперион", "ctx", "deepseek-flash", "hash"));
		assertEquals("Гиперион", s.get("k1").translation());
		assertTrue(s.putUser("item_name|hyperion", "item_name", "Hyperion", "Мой Гиперион"));
		assertEquals("Мой Гиперион", s.getUser("item_name|hyperion").translation());
		// LLM не перезаписывает ручную правку
		assertFalse(s.putLlm("item_name|hyperion", "item_name", "Hyperion", "hyperion", "Другое", "ctx", "m", "h"));
		assertEquals("Мой Гиперион", s.get("item_name|hyperion").translation());
		s.addUsage(1, 100, 50);
		assertEquals(1, s.usageToday()[0]);
		s.recordMissing("item_name", "Some Item", "some item", "tooltip");
		s.recordMissing("item_name", "Some Item", "some item", "tooltip");
		assertEquals(1, s.missingCount());
		Path csv = dir.resolve("missing.csv");
		assertEquals(1, s.exportMissing(csv));
		String text = Files.readString(csv, StandardCharsets.UTF_8);
		assertTrue(text.startsWith("\ufeff"));
		assertTrue(text.contains("Some Item"));
		s.close();

		TranslationStore s2 = new TranslationStore(db, dir.resolve("native"));
		assertEquals("Мой Гиперион", s2.get("item_name|hyperion").translation());
		assertEquals(1, s2.missingCount());
		s2.close();
	}

	@Test
	void purgeLegacyDeepRemovesOnlyOldDeepKeys(@TempDir Path dir) throws Exception {
		try (TranslationStore s = new TranslationStore(dir.resolve("d.db"), dir.resolve("native"))) {
			assertTrue(s.putLlm("deep|legacyhash", "deep", "src", "src", "Старый разбор", "item", "m", "deep"));
			assertTrue(s.putLlm("deep:v2:newhash", "deep", "src", "src", "Новый разбор", "item", "m", "deep"));
			assertTrue(s.putLlm("ability|v4|foo", "ability", "Foo", "foo", "Бар", "ctx", "m", "h"));
			assertEquals(1, s.purgeLegacyDeep());
			assertNull(s.get("deep|legacyhash"));
			assertNotNull(s.get("deep:v2:newhash"));
			assertNotNull(s.get("ability|v4|foo"));
		}
	}

	@Test
	void purgeRemovesOnlyOldAutoVersions(@TempDir Path dir) throws Exception {
		try (TranslationStore s = new TranslationStore(dir.resolve("c.db"), dir.resolve("native"))) {
			assertTrue(s.putLlm("item_name|v2|hyperion", "item_name", "Hyperion", "hyperion", "Старый", "ctx", "m", "h"));
			assertTrue(s.putLlm("item_name|v3|hyperion", "item_name", "Hyperion", "hyperion", "Новый", "ctx", "m", "h"));
			assertTrue(s.putUser("item_name|hyperion", "item_name", "Hyperion", "Ручной"));
			assertEquals(1, s.purgeAutoExceptVersion("3"));
			assertNull(s.get("item_name|v2|hyperion"), "старый auto должен быть удалён");
			assertNotNull(s.get("item_name|v3|hyperion"), "текущий auto остаётся");
			assertEquals("Ручной", s.get("item_name|hyperion").translation(), "ручная правка не затрагивается");
		}
	}
}
