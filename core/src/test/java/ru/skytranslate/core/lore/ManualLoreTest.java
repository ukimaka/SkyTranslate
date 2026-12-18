package ru.skytranslate.core.lore;

import org.junit.jupiter.api.Test;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.text.TextNormalizer;

import static org.junit.jupiter.api.Assertions.*;

/** Бонусы комплектов из базы: точные строки и строки с изменившимся числом надетых частей. */
class ManualLoreTest {
	private static BaseData base() {
		BaseData b = new BaseData();
		b.abilities.put(TextNormalizer.normalizeKey("Tiered Bonus: Glossy Mineralworks (0/4)"),
				"Ступенчатый бонус: Глянцевые рудоделы (0/4)");
		b.abilities.put(TextNormalizer.normalizeKey("Full Set Bonus: Absorb (0/4)"),
				"Бонус полного комплекта: Впитывание (0/4)");
		b.abilities.put(TextNormalizer.normalizeKey("Tiered Bonus: Season of Giving"),
				"Ступенчатый бонус: Новогодняя щедрость");
		return b;
	}

	@Test
	void tieredBonusExactAndDynamicCount() {
		BaseData b = base();
		ManualLore.Result r0 = ManualLore.translate(b, "Tiered Bonus: Glossy Mineralworks (0/4)", false);
		assertNotNull(r0);
		assertEquals("Ступенчатый бонус: Глянцевые рудоделы (0/4)", r0.text());
		assertEquals(ManualLore.Category.ABILITY, r0.category());
		// Когда надето 2 части, в тултипе «(2/4)» — ручной слой сохраняет число и не шлёт строку в LLM.
		ManualLore.Result r2 = ManualLore.translate(b, "Tiered Bonus: Glossy Mineralworks (2/4)", false);
		assertNotNull(r2);
		assertEquals("Ступенчатый бонус: Глянцевые рудоделы (2/4)", r2.text());
	}

	@Test
	void fullSetAndCountlessTieredBonusKeepProgress() {
		BaseData b = base();
		ManualLore.Result full = ManualLore.translate(b, "Full Set Bonus: Absorb (3/4)", false);
		assertNotNull(full);
		assertEquals("Бонус полного комплекта: Впитывание (3/4)", full.text());
		ManualLore.Result season = ManualLore.translate(b, "Tiered Bonus: Season of Giving (1/4)", false);
		assertNotNull(season);
		assertEquals("Ступенчатый бонус: Новогодняя щедрость (1/4)", season.text());
		ManualLore.Result noCount = ManualLore.translate(b, "Tiered Bonus: Season of Giving", false);
		assertNotNull(noCount);
		assertEquals("Ступенчатый бонус: Новогодняя щедрость", noCount.text());
	}

	@Test
	void unknownTieredBonusFallsThroughToCacheOrLlm() {
		assertNull(ManualLore.translate(base(), "Tiered Bonus: Unknown Name (0/4)", false));
	}

	@Test
	void tieredHeaderIsAbilityGroup() {
		assertTrue(LorePipeline.isAbilityHeader("Tiered Bonus: Glossy Mineralworks (0/4)"));
		assertTrue(LorePipeline.isAbilityHeader("Tiered Bonus: Feast (2/4)"));
		assertTrue(LorePipeline.isAbilityHeader("Full Set Bonus: Absorb (0/4)"));
	}
}
