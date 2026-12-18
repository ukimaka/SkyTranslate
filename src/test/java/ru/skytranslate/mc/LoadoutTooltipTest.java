package ru.skytranslate.mc;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Имена лоудаутов задают игроки: их не переводим, статические подписи — переводим. */
class LoadoutTooltipTest {
	@Test
	void loadoutIconIsDetectedByTooltipMarkers() {
		List<String> icon = List.of(
				"Hunting",
				"Left-click to equip!",
				"HOTF: Heart of the Forest 2",
				"Selecting this loadout applies a 10m",
				"cooldown to swapping HOTF slots!");
		assertTrue(LoadoutTooltip.isLoadoutIcon("Hunting", icon));
		// Даже если тултип без HOTM/HOTF, но с явными строками бонуса/экипировки.
		assertTrue(LoadoutTooltip.isLoadoutIcon("Mining", List.of("Mining", "Left-click to equip!", "Armor: Mineral Helmet")));
		assertTrue(LoadoutTooltip.isLoadoutIcon("Mining", List.of("Mining", "Left-click to equip!"), true),
				"на экране Loadouts одного «Left-click to equip!» достаточно");
	}

	@Test
	void ordinaryItemTooltipIsNotLoadout() {
		assertFalse(LoadoutTooltip.isLoadoutIcon("Fabled Atomsplit Katana", List.of(
				"Fabled Atomsplit Katana", "Damage: +325 (+20)", "Strength: +195 (+20) (+75)")));
		assertFalse(LoadoutTooltip.isLoadoutIcon("Rename Loadout", List.of(
				"Rename Loadout", "Current Name: Hunting", "Click to rename!")));
	}

	@Test
	void currentNameAndLoadoutLinesPreservePlayerName() {
		assertEquals("Текущее имя: Hunting", LoadoutTooltip.protectedLoreLine("Current Name: Hunting"));
		assertEquals("Текущее имя: Мой сет 2", LoadoutTooltip.protectedLoreLine("  current name :  Мой сет 2 "));
		assertEquals("Комплект: My Loadout", LoadoutTooltip.protectedLoreLine("Loadout: My Loadout"));
		assertNull(LoadoutTooltip.protectedLoreLine("Current: Silky"), "игровое название камня силы не защищаем");
		assertNull(LoadoutTooltip.protectedLoreLine("Click to rename!"));
	}

	@Test
	void loadoutScreenTitleRecognized() {
		assertTrue(LoadoutTooltip.isLoadoutScreen("(1/3) Loadouts"));
		assertTrue(LoadoutTooltip.isLoadoutScreen("Loadout"));
		assertFalse(LoadoutTooltip.isLoadoutScreen("(1/3) Loadouts и ещё"));
		assertFalse(LoadoutTooltip.isLoadoutScreen(null));
	}
}
