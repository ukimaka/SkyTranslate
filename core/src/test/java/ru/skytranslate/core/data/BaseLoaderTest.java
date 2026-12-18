package ru.skytranslate.core.data;

import org.junit.jupiter.api.Test;

import ru.skytranslate.core.lore.ManualLore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class BaseLoaderTest {
	private static BaseData load() {
		Path dir = Path.of("../SkyTranslate/data").toAbsolutePath().normalize();
		if (!Files.isDirectory(dir)) dir = Path.of("/home/baka/SkyTranslate/data");
		org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(dir), "owner data dir not present");
		return BaseLoader.loadDirectory(dir);
	}

	@Test
	void loadsOwnerData() {
		BaseData d = load();
		assertTrue(d.byId.size() > 5000, "items by id");
		assertTrue(d.itemsByName.size() > 5000, "items by name");
		assertTrue(d.npcByName.size() > 400, "npcs");
		assertTrue(d.mobByName.size() > 300, "mobs");
		assertEquals(93, d.stats.size());
		// 657 исходных строк + 35 ступенчатых бонусов (alpha.10).
		assertEquals(692, d.abilities.size());
		assertEquals(139, d.glossary.size());
		assertEquals("Ступенчатый бонус: Глянцевые рудоделы (0/4)", d.lookupAbilityExact("Tiered Bonus: Glossy Mineralworks (0/4)"));
		assertNotNull(d.lookupAbilityExact("Tiered Bonus: Unearthed (0/8)"));
		assertNotNull(d.lookupAbilityExact("Tiered Bonus: Season of Giving"));
		assertTrue(d.glossary.stream().anyMatch(g -> "Tiered Bonus".equals(g.termEn()) && "Ступенчатый бонус".equals(g.termRu())));
		// Контекстные слова не должны быть глобальными терминами: «Бу!» остаётся только у бонуса Great Spook.
		assertTrue(d.glossary.stream().noneMatch(g -> "Spooky".equalsIgnoreCase(g.termEn())), "Spooky не должен быть глобальным термином глоссария");
		assertTrue(d.glossary.stream().noneMatch(g -> "Бу!".equals(g.termRu())), "«Бу!» не должно быть глобальным переводом");
		assertEquals("Бонус полного комплекта: Бу! (0/4)", d.lookupAbilityExact("Full Set Bonus: Spooky (0/4)"),
				"привязанный к Great Spook перевод должен сохраниться");
		assertEquals("Зачарованный алмаз", d.findItemByName("Enchanted Diamond").ruName);
		assertEquals("Здоровье", d.lookupStat("Health"));
		assertTrue(d.isKeepTerm("SkyBlock"));
		assertNotNull(d.lookupAbility("Ability: A bit of Impalement  LEFT CLICK"));
		assertTrue(d.byName.containsKey("hyperion"));
	}

	@Test
	void duplicateNamesPreferManualTranslation() {
		BaseData d = load();
		ItemEntry e = d.findItemByName("Enchanted Diamond");
		assertNotNull(e);
		assertTrue(e.isNameManual());
	}

	@Test
	void everyTieredBonusInDataHasManualTranslation() {
		BaseData d = load();
		Pattern header = Pattern.compile("^Tiered Bonus:\\s*(.+?)\\s*\\((\\d+)/(\\d+)\\)$");
		Set<String> names = new LinkedHashSet<>();
		for (ItemEntry e : d.byId.values()) {
			if (e.loreEn == null || e.loreEn.isBlank()) continue;
			for (String line : e.loreEn.replace("\r", "").split("\n")) {
				Matcher m = header.matcher(line.trim());
				if (!m.matches()) continue;
				names.add(m.group(1));
				ManualLore.Result r = ManualLore.translate(d, line.trim(), false);
				assertNotNull(r, "нет ручного перевода для «" + line.trim() + "»");
				assertTrue(r.text().startsWith("Ступенчатый бонус: "), "странный перевод: " + r.text());
				assertTrue(r.text().endsWith("(" + m.group(2) + "/" + m.group(3) + ")"), "потерян счётчик: " + r.text());
				// Число надетых частей может отличаться от (0/N) в базе.
				String changed = "Tiered Bonus: " + m.group(1) + " (1/" + m.group(3) + ")";
				ManualLore.Result r2 = ManualLore.translate(d, changed, false);
				assertNotNull(r2, "нет перевода при другом числе частей: " + changed);
				assertTrue(r2.text().endsWith("(1/" + m.group(3) + ")"), "неверный счётчик: " + r2.text());
			}
		}
		assertTrue(names.size() >= 35, "ожидались все ступенчатые бонусы из данных, найдено " + names.size());
	}
}
