package ru.skytranslate.core.service;

import org.junit.jupiter.api.Test;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.data.BaseData;

import static org.junit.jupiter.api.Assertions.*;

class LocationAndGroupTest {
	@Test
	void locationLineClassifierHandlesScoreboardAndTabForms() {
		BaseData b = new BaseData();
		assertTrue(b.isLocationLine("Garden"));
		assertTrue(b.isLocationLine("⏣ Garden"));
		assertTrue(b.isLocationLine("Area: Private Island"));
		assertTrue(b.isLocationLine("Location: The Rift"));
		assertTrue(b.isLocationLine("Golemforge"));
		assertTrue(b.isLocationLine("Garden (Coop)"));
		assertFalse(b.isLocationLine("Purse: 529,179"));
		assertFalse(b.isLocationLine("Pet: Enderman"));
		assertFalse(b.isLocationLine("Active Effects"));
		assertFalse(b.isLocationLine("Late Summer 28th"));
		assertFalse(b.isLocationLine(""));
	}

	@Test
	void newGroupsMapToKinds() {
		Config c = new Config();
		TranslationService s = new TranslationService(new BaseData(), null, c, null);
		assertTrue(s.groupEnabled(TranslationKind.ITEM_NAME));
		assertTrue(s.groupEnabled(TranslationKind.STAT));
		assertTrue(s.groupEnabled(TranslationKind.ABILITY));
		assertFalse(s.groupEnabled(TranslationKind.PLAYER_CHAT), "сообщения игроков по умолчанию выключены");
		assertTrue(s.groupEnabled(TranslationKind.CHAT_NPC));
		assertTrue(s.groupEnabled(TranslationKind.CHAT_SYSTEM));
		assertTrue(s.groupEnabled(TranslationKind.TAB));
		assertTrue(s.groupEnabled(TranslationKind.SIDEBAR));

		c.groups.itemStats = false;
		assertFalse(s.groupEnabled(TranslationKind.STAT));
		assertTrue(s.groupEnabled(TranslationKind.ITEM_NAME));
		c.groups.locations = false;
		assertFalse(s.groupEnabled(TranslationKind.LOCATION));
		c.groups.containerTitles = false;
		assertFalse(s.groupEnabled(TranslationKind.MENU_TITLE));
		c.groups.bossBar = false;
		assertFalse(s.groupEnabled(TranslationKind.BOSS_BAR));
		c.groups.signs = false;
		assertFalse(s.groupEnabled(TranslationKind.SIGN));
		c.groups.npcs = false;
		assertFalse(s.groupEnabled(TranslationKind.NPC_NAME));
		assertTrue(s.groupEnabled(TranslationKind.MOB_NAME));
		c.groups.mobs = false;
		assertFalse(s.groupEnabled(TranslationKind.MOB_NAME));
		c.groups.playerMessages = true;
		assertTrue(s.groupEnabled(TranslationKind.PLAYER_CHAT));
	}
}
