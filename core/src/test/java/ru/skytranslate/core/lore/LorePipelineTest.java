package ru.skytranslate.core.lore;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LorePipelineTest {
	@Test
	void classifiesStandaloneAndParagraphLines() {
		assertTrue(LorePipeline.isStandalone("LEGENDARY DUNGEON SWORD"));
		assertTrue(LorePipeline.isStandalone("Health: +120"));
		assertTrue(LorePipeline.isStandalone("Ability: Greed"));
		assertTrue(LorePipeline.isStandalone("Sharpness V"));
		assertTrue(LorePipeline.isStandalone("--------------------"));
		assertTrue(LorePipeline.isStandalone(""));
		assertFalse(LorePipeline.isStandalone("Deals 100 damage to enemies within 5 blocks."));
		assertFalse(LorePipeline.isStandalone("Grants a chance to strike down enemies."));
		assertFalse(LorePipeline.isStandalone("Talk to Jerry on your island."));
	}

	@Test
	void joinKeepsLines() {
		assertEquals("First line\nSecond line", LorePipeline.joinParagraph(List.of("First line", "Second line")));
	}

	@Test
	void splitUsesModelLinesWhenCountMatches() {
		var out = LorePipeline.splitProportional("Первая строка\nВторая строка", List.of("First line", "Second line"));
		assertEquals(List.of("Первая строка", "Вторая строка"), out);
	}

	@Test
	void splitRewrapsWhenModelChangedLineCount() {
		var out = LorePipeline.splitProportional("Первая строка продолжается и вторая строка тоже здесь", List.of("First line continues", "and second line here"));
		assertEquals(2, out.size());
		assertFalse(out.get(0).isBlank());
		assertFalse(out.get(1).isBlank());
		assertTrue((out.get(0) + " " + out.get(1)).contains("вторая строка тоже здесь"));
	}

	@Test
	void detectsSoulboundMarkers() {
		assertTrue(LorePipeline.isSoulboundLine("* Co-op Soulbound *"));
		assertTrue(LorePipeline.isSoulboundLine("* Soulbound *"));
		assertTrue(LorePipeline.isSoulboundLine("* Coop Soulbound *"));
		assertFalse(LorePipeline.isSoulboundLine("* Co-op Soulbound"));
		assertFalse(LorePipeline.isSoulboundLine("Soulbound item"));
		assertFalse(LorePipeline.isSoulboundLine(null));
	}

	@Test
	void detectsEnchantmentListsIncludingModAddedLines() {
		assertTrue(LorePipeline.isEnchantmentLine("Sharpness V"));
		assertTrue(LorePipeline.isEnchantmentLine("Flowstate III, Compact IX, Cleave V"));
		assertTrue(LorePipeline.isEnchantmentLine("Bane of Arthropods VI, Critical VI, Drain III"));
		assertFalse(LorePipeline.isEnchantmentLine("Talk to I"));
		assertFalse(LorePipeline.isEnchantmentLine("Grants +25% damage"));
		assertFalse(LorePipeline.isEnchantmentLine(""));
	}

	@Test
	void splitKeepsBulletItemsWhenModelMergesThem() {
		var original = List.of("⁍ +30% Strength", "⁍ Multiply Intelligence by 1.25x", "⁍ +200 Ferocity");
		var merged = "⁍ +30% Сила ⁍ Умножает интеллект на 1.25x ⁍ +200 Свирепость";
		var out = LorePipeline.splitProportional(merged, original);
		assertEquals(3, out.size(), out.toString());
		assertEquals("⁍ +30% Сила", out.get(0));
		assertEquals("⁍ Умножает интеллект на 1.25x", out.get(1));
		assertEquals("⁍ +200 Свирепость", out.get(2));
	}

	@Test
	void splitSingleLine() {
		assertEquals(List.of("Привет мир"), LorePipeline.splitProportional("Привет\nмир", List.of("Hello world")));
	}
}
