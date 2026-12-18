package ru.skytranslate.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Страховочный перевод имён перед отрисовкой: не трогаем ники игроков, русский текст и даты. */
class EntityNameTagsTest {
	@Test
	void onlyEnglishUntranslatedNamesNeedFinalPass() {
		assertTrue(EntityNameTags.shouldTranslateFinal("Blacksmith"));
		assertTrue(EntityNameTags.shouldTranslateFinal("⏣ Private Island"));
		assertTrue(EntityNameTags.shouldTranslateFinal("[Lv33] Crypt Ghoul"));
		assertFalse(EntityNameTags.shouldTranslateFinal("Кузнец"));
		assertFalse(EntityNameTags.shouldTranslateFinal("Кузнец Blacksmith"), "смешанную строку с кириллицей не трогаем");
		assertFalse(EntityNameTags.shouldTranslateFinal("12/18/2026 m8AW"));
		assertFalse(EntityNameTags.shouldTranslateFinal("02:07pm"));
		assertFalse(EntityNameTags.shouldTranslateFinal("www.hypixel.net"));
		assertFalse(EntityNameTags.shouldTranslateFinal("   "));
		assertFalse(EntityNameTags.shouldTranslateFinal(null));
	}

	@Test
	void noEntityMeansNoKind() {
		assertNull(EntityNameTags.kindFor(null));
	}
}
