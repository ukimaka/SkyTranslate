package ru.skytranslate.core.text;

import org.junit.jupiter.api.Test;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.service.TranslationKind;

import static org.junit.jupiter.api.Assertions.*;

class LeftoverEnglishTest {
	@Test
	void detectsMixedEnglishRussianTranslation() {
		var words = LeftoverEnglish.find("Take 29.4% less damage from Ender mobs",
				"Take 29.4% less damage from эндер-мобов", TranslationKind.ABILITY, new BaseData());
		assertTrue(words.contains("Take") && words.contains("damage") && words.contains("from"), words.toString());
		assertTrue(LeftoverEnglish.hasSubstantial("Take 29.4% less damage from Ender mobs",
				"Take 29.4% less damage from эндер-мобов", TranslationKind.ABILITY, new BaseData()));
	}

	@Test
	void cleanRussianAndAllowedLatinAreNotFlagged() {
		BaseData b = new BaseData();
		b.keepTerms.add("Plasmaflux");
		assertFalse(LeftoverEnglish.hasSubstantial("Take 29.4% less damage from Ender mobs",
				"Получаемый урон от эндер-мобов снижается на 29.4%", TranslationKind.ABILITY, b));
		assertFalse(LeftoverEnglish.hasSubstantial("Orb Buff: Plasmaflux", "Эффект сферы: Plasmaflux", TranslationKind.LORE_LINE, b),
				"Plasmaflux в KEEP-терминах можно оставить");
		assertTrue(LeftoverEnglish.hasSubstantial("Orb Buff: Plasmaflux", "Эффект сферы: Plasmaflux", TranslationKind.LORE_LINE, new BaseData()),
				"без KEEP-термина английское название — недоработка");
		assertFalse(LeftoverEnglish.isBlocking("Orb Buff: Plasmaflux", "Эффект сферы: Plasmaflux", TranslationKind.LORE_LINE, new BaseData()),
				"одиночное имя собственное не отклоняем после ретрая");
		assertTrue(LeftoverEnglish.isBlocking("Take less damage from Ender mobs", "Take less damage from эндер-мобов", TranslationKind.ABILITY, new BaseData()));
		assertTrue(LeftoverEnglish.isBlocking("Orb Buff: Plasmaflux", "Plasmaflux", TranslationKind.LORE_LINE, new BaseData()), "без русского текста — блокируем");
		assertFalse(LeftoverEnglish.hasSubstantial("Deal 100 DPS", "Наносит 100 DPS урона", TranslationKind.LORE_LINE, new BaseData()));
		assertFalse(LeftoverEnglish.hasSubstantial("SkyBlock item", "Предмет SkyBlock", TranslationKind.LORE_LINE, new BaseData()));
		assertEquals(java.util.List.of(), LeftoverEnglish.find("Take damage", "Take damage", TranslationKind.CHAT_SYSTEM, new BaseData()));
	}

	@Test
	void flagsLowercaseWordOrTwoNamesFromSource() {
		assertTrue(LeftoverEnglish.hasSubstantial("Grants damage", "Даёт damage врагам", TranslationKind.LORE_LINE, new BaseData()));
		assertTrue(LeftoverEnglish.hasSubstantial("Reward: Spooky Cupcake", "Награда: Spooky Cupcake", TranslationKind.LORE_LINE, new BaseData()));
	}
}
