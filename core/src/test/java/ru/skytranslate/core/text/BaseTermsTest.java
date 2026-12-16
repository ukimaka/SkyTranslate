package ru.skytranslate.core.text;

import org.junit.jupiter.api.Test;
import ru.skytranslate.core.data.BaseData;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BaseTermsTest {
	private static BaseData base() {
		BaseData b = new BaseData();
		b.keepTerms = List.of("SkyBlock");
		b.pretranslatedTerms = List.of(Map.entry("greed", "Алчность"), Map.entry("magic find", "Магическое везение"), Map.entry("kuudra", "Кудра"));
		b.pretranslatedExact.put("greed", "Алчность");
		return b;
	}

	@Test
	void findsLongestTermsAtWordBoundaries() {
		BaseData b = base();
		var hints = b.findTermHints("Use Greed and Magic Find near Kuudra; SkyBlock");
		assertEquals(3, hints.size(), "SkyBlock — KEEP, не требуется как TRANSLATE");
		assertTrue(hints.stream().anyMatch(h -> h.en().equals("greed") && h.ru().equals("Алчность")));
		assertTrue(hints.stream().anyMatch(h -> h.en().equals("magic find") && h.ru().equals("Магическое везение")));
		assertTrue(hints.stream().anyMatch(h -> h.en().equals("kuudra") && h.ru().equals("Кудра")));
		assertTrue(b.findTermHints("Greedy person").isEmpty(), "часть слова не должна считаться термином");
	}

	@Test
	void exactTermAndKeepLookup() {
		BaseData b = base();
		assertEquals("Алчность", b.lookupTermExact("Greed"));
		assertNull(b.lookupTermExact("Greed helps"));
		assertTrue(b.isKeepTerm("SkyBlock"));
		assertFalse(b.isKeepTerm("Greed"));
	}

	@Test
	void manualTermsAreNotForcedIntoNamespace() {
		BaseData b = base();
		MaskedText m = TextMasker.mask("Use Greed near Kuudra with 150 Coins", b);
		assertTrue(m.masked.contains("Greed"), "LLM должен видеть термин, чтобы склонять его");
		assertTrue(m.masked.contains("Kuudra"));
		assertTrue(m.masked.contains("⟦n0⟧"));
		assertEquals("Используй Алчность рядом с Кудрой и 150 монетами", m.restore("Используй Алчность рядом с Кудрой и ⟦n0⟧ монетами"));
	}
}
