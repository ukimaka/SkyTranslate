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
