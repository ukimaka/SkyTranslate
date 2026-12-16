package ru.skytranslate.core.text;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TermValidatorTest {
	@Test
	void acceptsRussianInflections() {
		assertTrue(TermValidator.containsInflected("Отправляйся к Кудрой", "Кудра"));
		assertTrue(TermValidator.containsInflected("с Кудрой", "Кудра"));
		assertTrue(TermValidator.containsInflected("даёт Алчностью", "Алчность"));
		assertTrue(TermValidator.containsInflected("к магическому везению", "Магическое везение"));
		assertTrue(TermValidator.containsInflected("Урон увеличен", "Урон"));
		assertTrue(TermValidator.containsInflected("много урона", "Урон"));
		assertTrue(TermValidator.containsInflected("Сила и здоровье", "Сила"));
		assertTrue(TermValidator.containsInflected("Health", "Health"));
	}

	@Test
	void rejectsSynonymsInsteadOfTerm() {
		assertFalse(TermValidator.containsInflected("Жадность помогает", "Алчность"));
		assertFalse(TermValidator.containsInflected("Магическое безумие растёт", "Магическое везение"));
		assertFalse(TermValidator.containsInflected("награда за Кудру", "Кудура"));
	}

	@Test
	void missingReportsUnusedTerms() {
		List<TermHint> req = List.of(new TermHint("Greed", "Алчность"), new TermHint("Kuudra", "Кудра"));
		assertEquals(2, TermValidator.missing("Жадность и Кудура", req).size());
		assertEquals(0, TermValidator.missing("Алчностью и Кудрой", req).size());
	}

	@Test
	void stemsAreStable() {
		assertEquals("алчност", TermValidator.stem("Алчность"));
		assertEquals("кудр", TermValidator.stem("Кудрой"));
		assertEquals("везен", TermValidator.stem("везению"));
		assertEquals("урон", TermValidator.stem("урона"));
	}
}
