package ru.skytranslate.core.validate;

import org.junit.jupiter.api.Test;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.data.GlossaryTerm;
import ru.skytranslate.core.data.ItemEntry;
import ru.skytranslate.core.data.TranslationStatus;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BaseValidatorTest {
	private static ItemEntry item(String id, String name, String ru, TranslationStatus st, String file) {
		return new ItemEntry(id, "", name, ru, "item", "swords", "", file, "m", "", "", st, TranslationStatus.TODO, file);
	}

	@Test
	void cleanBaseHasNoErrorsOrWarnings() {
		BaseData b = new BaseData();
		b.dataVersion = "1";
		b.byName.put("hyperion", item("HYPERION", "Hyperion", "Гиперион", TranslationStatus.MANUAL, "swords.csv"));
		b.stats.put("strength", "Сила");
		b.abilities.put("greed", "Алчность");
		b.glossary.add(new GlossaryTerm("SkyBlock", "SkyBlock", "APPROVED", true, ""));
		b.keepTerms = List.of("SkyBlock");
		var r = BaseValidator.validate(b);
		assertEquals(0, r.errors(), r.text());
		assertEquals(0, r.warnings(), r.text());
		assertTrue(r.text().contains("Ручных названий: 1"));
	}

	@Test
	void detectsLatinKeepConflictAndBadGender() {
		BaseData b = new BaseData();
		b.byName.put("a", item("A", "Alpha", "Alpha", TranslationStatus.MANUAL, "a.csv"));
		b.byName.put("b", item("B", "Beta", "Бета", TranslationStatus.KEEP, "a.csv"));
		b.byName.put("c", new ItemEntry("C", "", "Gamma", "Гамма", "item", "", "", "a.csv", "xx", "", "", TranslationStatus.MANUAL, TranslationStatus.TODO, ""));
		b.byName.put("d", item("D", "Delta", "Дельта", TranslationStatus.MANUAL, "a.csv"));
		b.byName.put("e", item("E", "Delta", "Другая дельта", TranslationStatus.MANUAL, "a.csv"));
		b.glossary.add(new GlossaryTerm("Kuudra", "Кудра", "APPROVED", true, ""));
		b.warnings.add("битый файл");
		var r = BaseValidator.validate(b);
		assertTrue(r.errors() > 0, "KEEP с текстом — ошибка");
		assertTrue(r.text().contains("Alpha"), "латиница в ручном переводе");
		assertTrue(r.text().contains("xx"), "нестандартный род");
		assertTrue(r.text().contains("KEEP, но заполнен"), "конфликт статуса");
		assertTrue(r.text().contains("Дубли терминов глоссария") || r.text().contains("KEEP, но указан перевод"), "проблема глоссария");
		assertTrue(r.text().contains("Загрузчик: битый файл"));
		assertTrue(r.warnings() >= 4);
	}

	@Test
	void detectsStatAndAbilityMismatchWithGlossary() {
		BaseData b = new BaseData();
		b.stats.put("magic find", "Магическое везение");
		b.abilities.put("pursuit", "Охота за трофеями");
		b.glossary.add(new GlossaryTerm("Magic Find", "Магическая находка", "APPROVED", false, ""));
		b.glossary.add(new GlossaryTerm("Pursuit", "Неуловимость", "APPROVED", false, ""));
		b.glossary.add(new GlossaryTerm("Strength", "Сила", "APPROVED", false, ""));
		b.stats.put("strength", "Сила");
		var r = BaseValidator.validate(b);
		assertEquals(0, r.errors(), r.text());
		assertTrue(r.text().contains("Расхождения статы/способности ↔ глоссарий (2)"), r.text());
		assertTrue(r.text().contains("Magic Find"), r.text());
		assertTrue(r.text().contains("Pursuit"), r.text());
		assertFalse(r.text().contains("«Strength»"), "совпадающие термины не должны попадать в расхождения");
	}

	@Test
	void nullBaseIsReported() {
		var r = BaseValidator.validate(null);
		assertEquals(1, r.errors());
		assertTrue(r.text().contains("База не загружена"));
	}
}
