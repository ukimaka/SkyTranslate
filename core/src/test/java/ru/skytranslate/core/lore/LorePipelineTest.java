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
	void splitSingleLine() {
		assertEquals(List.of("Привет мир"), LorePipeline.splitProportional("Привет\nмир", List.of("Hello world")));
	}
}
