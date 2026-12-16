package ru.skytranslate.core.data;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UserGlossaryTest {
	private static BaseData base() {
		BaseData b = new BaseData();
		b.stats.put("magic find", "Магическое везение");
		b.abilities.put("greed", "Алчность");
		b.byName.put("hyperion", new ItemEntry("HYPERION", "", "Hyperion", "Гиперион", "item", "swords", "", "", "", "", "", TranslationStatus.MANUAL, TranslationStatus.TODO, ""));
		b.glossary.add(new GlossaryTerm("Kuudra", "Кудра", "APPROVED", false, ""));
		b.glossary.add(new GlossaryTerm("SkyBlock", "SkyBlock", "APPROVED", true, ""));
		b.rebuildTermIndex();
		return b;
	}

	@Test
	void userTermOverridesBaseStatAndAppearsInExactAndHints() {
		BaseData b = base();
		b.applyUserGlossary(List.of(new UserGlossaryTerm("Magic Find", "Магия (тест)", false, "")));
		assertEquals("Магия (тест)", b.lookupStat("Magic Find"));
		assertEquals("Магия (тест)", b.lookupTermExact("Magic Find"));
		assertTrue(b.findTermHints("Use Magic Find").stream().anyMatch(h -> h.en().equals("magic find") && h.ru().equals("Магия (тест)")));
		assertTrue(b.glossary.stream().anyMatch(g -> g.termEn().equals("Magic Find") && "USER".equals(g.status())));
	}

	@Test
	void userKeepTermAndOverrideKeepToTranslate() {
		BaseData b = base();
		b.applyUserGlossary(List.of(new UserGlossaryTerm("SkyBlock", "СкайБлок", false, ""), new UserGlossaryTerm("Greed", "", true, "")));
		assertEquals("СкайБлок", b.lookupTermExact("SkyBlock"));
		assertTrue(b.findTermHints("SkyBlock and Greed").stream().anyMatch(h -> h.en().equals("skyblock") && h.ru().equals("СкайБлок")));
		assertFalse(b.isKeepTerm("SkyBlock"), "пользовательский перевод снимает базовый KEEP");
		assertTrue(b.isKeepTerm("Greed"), "пользовательский KEEP работает");
		b.applyUserGlossary(List.of(new UserGlossaryTerm("SkyBlock", "СкайБлок", false, ""), new UserGlossaryTerm("Kuudra", "", true, "")));
		assertTrue(b.isKeepTerm("Kuudra"));
		assertNull(b.lookupTermExact("Kuudra"));
	}

	@Test
	void applyingWithoutUserTermsRestoresBase() {
		BaseData b = base();
		b.applyUserGlossary(List.of(new UserGlossaryTerm("Magic Find", "Магия (тест)", false, "")));
		b.applyUserGlossary(List.of());
		assertEquals("Магическое везение", b.lookupStat("Magic Find"));
		assertEquals("Кудра", b.lookupTermExact("Kuudra"));
	}
}
