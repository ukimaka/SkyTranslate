package ru.skytranslate.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Даты/время/код лобби и ссылки на scoreboard не переводим — форматирование и пробелы остаются исходными. */
class DateSkipTest {
	@Test
	void skipsDateLobbyCodeTimeIconsAndUrls() {
		assertTrue(MixinTranslate.isPureDateOrTime("12/18/2026 m109dR"), "дата + код лобби Custom Scoreboard");
		assertTrue(MixinTranslate.isPureDateOrTime("12/18/2026"));
		assertTrue(MixinTranslate.isPureDateOrTime("10:55am ☽"), "время с иконкой");
		assertTrue(MixinTranslate.isPureDateOrTime("☀ 12:00pm ☀"));
		assertTrue(MixinTranslate.isPureDateOrTime("14:30"));
		assertTrue(MixinTranslate.isPureDateOrTime("www.hypixel.net"));
		assertTrue(MixinTranslate.isPureDateOrTime("https://hypixel.net/"));
		assertTrue(MixinTranslate.isPureDateOrTime("2026-12-18"));
	}

	@Test
	void translatesSeasonEventsAndStats() {
		assertFalse(MixinTranslate.isPureDateOrTime("Early Autumn 7h"), "название сезона/ивента должно переводиться");
		assertFalse(MixinTranslate.isPureDateOrTime("Harvest Feast"));
		assertFalse(MixinTranslate.isPureDateOrTime("Purse: 529,804"));
		assertFalse(MixinTranslate.isPureDateOrTime("Ранняя осень 7ч"));
		assertFalse(MixinTranslate.isPureDateOrTime("SKYBLOCK"));
	}

	@Test
	void skyBlockSeasonAndDayAreTranslatedDeterministically() {
		assertEquals("Ранняя осень, 7-й день", MixinTranslate.seasonDayRu("Early Autumn 7th"));
		assertEquals("Поздняя зима, 21-й день", MixinTranslate.seasonDayRu("Late Winter 21st"));
		assertEquals("Раннее лето, 1-й день", MixinTranslate.seasonDayRu("Early Summer 1st"));
		assertEquals("Поздняя весна, 2-й день", MixinTranslate.seasonDayRu("Late Spring 2nd"));
		assertEquals("Ранняя зима, 3-й день", MixinTranslate.seasonDayRu("Early Winter 3rd"));
		assertNull(MixinTranslate.seasonDayRu("Early Autumn 7h"), "время дня не путаем с порядковым числом");
		assertNull(MixinTranslate.seasonDayRu("Purse: 529,804"));
	}
}
