package ru.skytranslate.core.text;

import org.junit.jupiter.api.Test;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.data.BaseLoader;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RussianDeclensionTest {
	private static BaseData base() {
		for (Path p : new Path[]{Path.of("data_snapshot"), Path.of("../data_snapshot"), Path.of("../../data_snapshot")}) {
			if (Files.isDirectory(p.resolve("items_by_category"))) return BaseLoader.loadDirectory(p);
		}
		throw new IllegalStateException("data_snapshot not found");
	}

	@Test
	void declinesBaseStatPhrasesInGenitiveAndAccusative() {
		assertEquals("Скорости добычи", RussianDeclension.genitive("Скорость добычи"));
		assertEquals("Обучаемости бою", RussianDeclension.genitive("Обучаемость бою"));
		assertEquals("Удачи охотника", RussianDeclension.genitive("Удача охотника"));
		assertEquals("Урона", RussianDeclension.genitive("Урон"));
		assertEquals("Здоровья", RussianDeclension.genitive("Здоровье"));
		assertEquals("Силы", RussianDeclension.genitive("Сила"));
		assertEquals("Защиты", RussianDeclension.genitive("Защита"));
		assertEquals("Интеллекта", RussianDeclension.genitive("Интеллект"));
		assertEquals("Крит. шанса", RussianDeclension.genitive("Крит. шанс"));
		assertEquals("Сердец", RussianDeclension.genitive("Сердца"));
		assertEquals("Времени в Рифте", RussianDeclension.genitive("Время в Рифте"));
		assertEquals("Истинной защиты", RussianDeclension.genitive("Истинная защита"));
		assertEquals("Истинного урона", RussianDeclension.genitive("Истинный урон"));
		assertEquals("Магического везения", RussianDeclension.genitive("Магическое везение"));
		assertEquals("Эффективного здоровья", RussianDeclension.genitive("Эффективное здоровье"));
		assertEquals("Общей обучаемости", RussianDeclension.genitive("Общая обучаемость"));
		assertEquals("Избыточной маны", RussianDeclension.genitive("Избыточная мана"));
		assertEquals("Целебной энергии", RussianDeclension.genitive("Целебная энергия"));
		assertEquals("Лечебной мощи", RussianDeclension.genitive("Лечебная мощь"));
		assertEquals("Подводного дыхания", RussianDeclension.genitive("Подводное дыхание"));
		assertEquals("Буйного цветения", RussianDeclension.genitive("Буйное цветение"));
		assertEquals("Стойкости к давлению", RussianDeclension.genitive("Стойкость к давлению"));
		assertEquals("Удачи краксов", RussianDeclension.genitive("Удача краксов"));
		assertEquals("Скорость добычи", RussianDeclension.accusative("Скорость добычи"));
		assertEquals("Силу", RussianDeclension.accusative("Сила"));
		assertEquals("Защиту", RussianDeclension.accusative("Защита"));
		assertEquals("Удачу охотника", RussianDeclension.accusative("Удача охотника"));
		assertEquals("Истинную защиту", RussianDeclension.accusative("Истинная защита"));
		assertEquals("Избыточную ману", RussianDeclension.accusative("Избыточная мана"));
		assertEquals("Сердца", RussianDeclension.accusative("Сердца"));
		assertEquals("Время в Рифте", RussianDeclension.accusative("Время в Рифте"));
	}

	@Test
	void detectsCasesFromEnglishContext() {
		BaseData b = base();
		String src = "Gain +45☯ Combat Wisdom against Endermen.";
		String pre = TermPretranslator.apply(b, src);
		assertTrue(pre.contains("обучаемости бою"), "после +45 — родительный: " + pre);
		assertFalse(pre.contains("Обучаемость бою"), pre);

		pre = TermPretranslator.apply(b, "Grants +250%  Mining Speed for 15s.");
		assertTrue(pre.contains("скорости добычи"), pre);
		pre = TermPretranslator.apply(b, "Increases  Mining Speed with part installed.");
		assertTrue(pre.contains("скорость добычи"), pre);
		pre = TermPretranslator.apply(b, "Ability: Mining Speed Boost RIGHT CLICK");
		assertEquals("Ability: Mining Speed Boost RIGHT CLICK", pre, "составное название способности не разрезаем на «скорости добычи Boost» — его целиком переводит модель по примеру из промпта");
		assertEquals("Скорость добычи: +250", TermPretranslator.apply(b, "Mining Speed: +250"));
		assertTrue(TermPretranslator.apply(b, "Deal +150%  damage to wolves.").contains("урона"));
		assertTrue(TermPretranslator.apply(b, "Take 29.4%  damage from wolves.").contains("урона"));
		assertTrue(TermPretranslator.apply(b, "Gain +5☯ Hunting Fortune against animals.").contains("удачи охотника"));
		assertTrue(TermPretranslator.apply(b, "Gain +50 Health.").contains("здоровья"));
		assertTrue(TermPretranslator.apply(b, "Increases Strength by 10.").contains("силу"));
		assertTrue(TermPretranslator.apply(b, "Gain +20 Strength.").contains("силы"));
		assertTrue(TermPretranslator.apply(b, "Deal more damage to wolves.").contains("урона"));
		assertTrue(TermPretranslator.apply(b, "Deal damage to wolves.").contains("урон"));
	}

	@Test
	void postFixCorrectsNominalFormsLeftByModel() {
		BaseData b = base();
		assertEquals("Даёт +45☯ обучаемости бою против Эндерменов.",
				RussianDeclension.fixStatCases(b, "Gain +45☯ Combat Wisdom against Endermen.", "Даёт +45☯ Обучаемость бою против Эндерменов."));
		assertEquals("Даёт +250% скорости добычи на 15 с.",
				RussianDeclension.fixStatCases(b, "Grants +250%  Mining Speed for 15s.", "Даёт +250% Скорость добычи на 15 с."));
		assertEquals("Способность: Ускорение скорости добычи ПКМ",
				RussianDeclension.fixStatCases(b, "Ability: Mining Speed Boost RIGHT CLICK", "Способность: Ускорение Скорость добычи ПКМ"));
		assertEquals("Увеличивает скорость добычи при установке детали.",
				RussianDeclension.fixStatCases(b, "Increases  Mining Speed with part installed.", "Увеличивает Скорость добычи при установке детали."));
		assertEquals("Скорость добычи: +250", RussianDeclension.fixStatCases(b, "Mining Speed: +250", "Скорость добычи: +250"));
		assertEquals("Получает 29.4%  урона от волков.",
				RussianDeclension.fixStatCases(b, "Take 29.4%  damage from wolves.", "Получает 29.4%  Урон от волков."));
		assertEquals("Даёт +5☯ удачи охотника против животных.",
				RussianDeclension.fixStatCases(b, "Gain +5☯ Hunting Fortune against animals.", "Даёт +5☯ Удача охотника против животных."));
		assertEquals("Даёт +45☯ обучаемости бою против Эндерменов.",
				RussianDeclension.fixStatCases(b, "Gain +45☯ Combat Wisdom against Endermen.", "Даёт +45☯ обучаемости бою против Эндерменов."));
		// Модель перестроила фразу и сделала «урон» подлежащим — именительный там правильный, не портим.
		assertEquals("Получаемый урон от эндер-мобов снижается на 29.4%.",
				RussianDeclension.fixStatCases(b, "Take 29.4% less damage from Ender mobs.", "Получаемый урон от эндер-мобов снижается на 29.4%."));
		assertEquals("Урон от эндер-мобов снижается на 29.4%.",
				RussianDeclension.fixStatCases(b, "Take 29.4% less damage from Ender mobs.", "Урон от эндер-мобов снижается на 29.4%."));
		assertEquals("Скорость добычи увеличивается на 250%.",
				RussianDeclension.fixStatCases(b, "Grants +250%  Mining Speed for 15s.", "Скорость добычи увеличивается на 250%."));
		// Реальные строки со скриншотов: иконка между глаголом/числом и статом не мешает триггеру.
		assertEquals("Увеличивает  скорость добычи при установке детали.",
				RussianDeclension.fixStatCases(b, "Increases  Mining Speed with part installed.", "Увеличивает  Скорость добычи при установке детали."));
		assertEquals("Даёт +250%  скорости добычи на 15 с.",
				RussianDeclension.fixStatCases(b, "Grants +250%  Mining Speed for 15s.", "Даёт +250%  Скорость добычи на 15 с."));
		assertEquals("Наносит +150%  урона волкам.",
				RussianDeclension.fixStatCases(b, "Deal +150%  damage to wolves.", "Наносит +150%  Урон волкам."));
		assertEquals("Получает -20%  урона от  животных.",
				RussianDeclension.fixStatCases(b, "Take -20%  damage from  animals.", "Получает -20%  Урон от  животных."));
	}

	@Test
	void allBaseStatsHaveForms() {
		BaseData b = base();
		assertTrue(b.statTerms().size() >= 90);
		for (var e : b.statTerms()) {
			String g = RussianDeclension.genitive(e.getValue());
			String a = RussianDeclension.accusative(e.getValue());
			assertFalse(g.isBlank(), "genitive for " + e);
			assertFalse(a.isBlank(), "accusative for " + e);
		}
	}
}
