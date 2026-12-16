package ru.skytranslate.core.data;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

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
		assertEquals(657, d.abilities.size());
		assertEquals(139, d.glossary.size());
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
}
