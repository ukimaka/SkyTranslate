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
}
