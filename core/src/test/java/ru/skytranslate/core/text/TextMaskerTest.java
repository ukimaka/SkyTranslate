package ru.skytranslate.core.text;

import org.junit.jupiter.api.Test;
import ru.skytranslate.core.data.BaseData;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TextMaskerTest {
	@Test
	void masksNumbersAndKeepTerms() {
		BaseData b = new BaseData();
		b.keepTerms = List.of("SkyBlock");
		MaskedText m = TextMasker.mask("SkyBlock gives +5% Coins and 1,234 XP", b);
		assertEquals("⟦k0⟧ gives ⟦n0⟧ Coins and ⟦n1⟧ XP", m.masked);
		assertEquals("SkyBlock даёт +5% монет и 1,234 опыта", m.restore("⟦k0⟧ даёт ⟦n0⟧ монет и ⟦n1⟧ опыта"));
	}

	@Test
	void restoreRejectsLostPlaceholders() {
		BaseData b = new BaseData();
		b.keepTerms = List.of("SkyBlock");
		MaskedText m = TextMasker.mask("SkyBlock gives 5 Coins", b);
		assertNull(m.restore("даёт 5 монет"));
		assertNull(m.restore("⟦k0⟧ даёт ⟦n0⟧ и ⟦n9⟧"));
	}

	@Test
	void noMaskNoPlaceholders() {
		MaskedText m = TextMasker.mask("Hello world", new BaseData());
		assertEquals("Hello world", m.masked);
		assertEquals("Привет мир", m.restore("Привет мир"));
	}

	@Test
	void smallCountsStayForPluralAgreement() {
		BaseData b = new BaseData();
		assertEquals("You received 1 Coin", TextMasker.mask("You received 1 Coin", b).masked);
		assertEquals("You received 2 Coins", TextMasker.mask("You received 2 Coins", b).masked);
		assertEquals("You received 21 Coins", TextMasker.mask("You received 21 Coins", b).masked);
		MaskedText m = TextMasker.mask("You received 21 Coins", b);
		assertEquals("Получено 21 монета", m.restore("Получено 21 монета"));
		// Большие числа, проценты и суффиксы по-прежнему маскируются.
		assertEquals("You received ⟦n0⟧ Coins", TextMasker.mask("You received 150 Coins", b).masked);
		assertEquals("Gain ⟦n0⟧ Coins", TextMasker.mask("Gain +5% Coins", b).masked);
		assertEquals("Gain ⟦n0⟧ Coins", TextMasker.mask("Gain 1k Coins", b).masked);
		assertEquals("Gain ⟦n0⟧", TextMasker.mask("Gain 100%", b).masked);
	}

	@Test
	void doublePlusCleanup() {
		BaseData b = new BaseData();
		MaskedText m = TextMasker.mask("Gain +125 Health.", b);
		assertEquals("Даёт +125 к здоровью.", m.restore("Даёт +⟦n0⟧ к здоровью."));
		assertEquals("Даёт +125 к здоровью.", m.restore("Даёт + +⟦n0⟧ к здоровью."));
	}

	@Test
	void dynamicMaskMasksSmallNumbers() {
		BaseData b = new BaseData();
		assertEquals("Lobby: ⟦n0⟧", TextMasker.mask("Lobby: 1", b, false).masked);
		assertEquals("Лобби: 1", TextMasker.mask("Lobby: 1", b, false).restore("Лобби: ⟦n0⟧"));
		assertEquals("Sale ends in ⟦n0⟧ seconds", TextMasker.mask("Sale ends in 5 seconds", b, false).masked);
	}

	@Test
	void romanNumeralsAndSignsKeptInPlaceholder() {
		MaskedText m = TextMasker.mask("Sharpness VII +150% Damage", new BaseData());
		assertEquals("Sharpness VII ⟦n0⟧ Damage", m.masked);
		assertEquals("Острота VII +150% урона", m.restore("Острота VII ⟦n0⟧ урона"));
	}
}

class StressCleanupTest {
	@org.junit.jupiter.api.Test
	void combiningAccentsAreRemovedFromLlmOutput() {
		BaseData b = new BaseData();
		MaskedText m = TextMasker.mask("Cubism V", b);
		assertEquals("Кубизм V", m.restore("Куби\u0301зм V"));
		assertEquals("Привет", TextNormalizer.stripStress("Приве\u0301т"));
	}

	@Test
	void ordinalSuffixesAndLobbyCodesAreNotTreatedAsNumberSuffixes() {
		// Custom Scoreboard: «Early Autumn 7th», «12/18/2026 m109BP».
		var d = TextMasker.mask("Early Autumn 7th", new BaseData(), false);
		assertFalse(d.masked.contains("7t"), "7th не должен превращаться в 7t: " + d.masked);
		assertTrue(d.masked.endsWith("th"), "окончание th должно остаться: " + d.masked);
		var lobby = TextMasker.mask("12/18/2026 m109BP", new BaseData(), false);
		assertFalse(lobby.masked.contains("109B"), "109BP не должно резаться на 109B: " + lobby.masked);
		assertTrue(lobby.masked.endsWith("BP"), "хвост BP должен остаться: " + lobby.masked);
		// Настоящие суффиксы и время не ломаем.
		var suffix = TextMasker.mask("Reward: 1k coins, 10M XP, 28h left", new BaseData(), false);
		assertTrue(suffix.masked.contains("⟦n0⟧"), "1k: " + suffix.masked);
		assertTrue(suffix.masked.contains("⟦n1⟧"), "10M: " + suffix.masked);
		assertEquals("⟦n0⟧h", TextMasker.mask("28h", new BaseData(), false).masked, "28h: число в плейсхолдере, h остаётся");
		var small = TextMasker.mask("Day 1st", new BaseData(), false);
		assertFalse(small.masked.contains("1s"), "1st не должен стать 1s: " + small.masked);
	}
}
