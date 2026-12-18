package ru.skytranslate.mc;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import ru.skytranslate.core.text.TextNormalizer;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Roundtrip legacy §-строк для совместимости с SkyblockAddons Compact Tab List. */
class LegacyTextTest {
	@Test
	void parsesAndSerializesLegacyColorsAndStyles() {
		String legacy = "§6Forges: §r§7EMPTY §l§aOK";
		Component c = LegacyText.fromLegacy(legacy);
		assertEquals("Forges: EMPTY OK", c.getString());
		String out = LegacyText.toLegacy(c);
		assertTrue(out.contains("Forges:"));
		assertTrue(out.contains("EMPTY"));
		assertTrue(out.contains("OK"));
		// Цвета/стили не потеряны: повторный разбор даёт тот же текст и стили.
		List<ComponentTranslator.Run> runs = ComponentTranslator.flatten(LegacyText.fromLegacy(out));
		boolean gold = runs.stream().anyMatch(r -> r.style() != null && r.style().getColor() != null
				&& r.style().getColor().getValue() == 0xFFAA00);
		boolean boldGreen = runs.stream().anyMatch(r -> r.style() != null && r.style().isBold()
				&& r.style().getColor() != null && r.style().getColor().getValue() == 0x55FF55);
		assertTrue(gold, "золотой цвет должен сохраниться: " + out);
		assertTrue(boldGreen, "жирный зелёный должен сохраниться: " + out);
	}

	@Test
	void handlesIconsAndPlainText() {
		String legacy = "§b✦ §fGarden";
		Component c = LegacyText.fromLegacy(legacy);
		assertEquals("✦ Garden", c.getString());
		String out = LegacyText.toLegacy(c);
		assertEquals("✦ Garden", TextNormalizer.clean(out));
		assertEquals("plain", LegacyText.fromLegacy("plain").getString());
		assertEquals("", LegacyText.fromLegacy(null).getString());
	}

	@Test
	void translatedSbaLineKeepsColorsAndLeadingIndent() {
		String legacy = " §r§7 1x Spider IX §r§7[§r§cFULL§r§7]§r";
		String out = SkyblockAddonsCompat.rebuildTranslatedLegacy(legacy, " 1x Паук IX [ПОЛНО]");
		assertNotNull(out);
		assertTrue(LegacyText.fromLegacy(out).getString().startsWith(" "), "ведущий отступ должен сохраниться: " + out);
		assertTrue(ComponentTranslator.plain(LegacyText.fromLegacy(out)).contains("Паук IX [ПОЛНО]"), out);
		boolean red = false, gray = false;
		for (ComponentTranslator.Run r : ComponentTranslator.flatten(LegacyText.fromLegacy(out))) {
			if (r.style() == null || r.style().getColor() == null) continue;
			int c = r.style().getColor().getValue();
			if (c == 0xFF5555 && r.text().contains("ПОЛНО")) red = true;
			if (c == 0xAAAAAA && r.text().contains("1x")) gray = true;
		}
		assertTrue(red, "красный цвет [FULL] должен сохраниться: " + out);
		assertTrue(gray, "серый цвет счётчика должен сохраниться: " + out);
	}

	@Test
	void sbaPlayerLinesAndNoClientAreLeftUntouched() {
		String line = "§b[329] §fAkamiku";
		assertEquals(line, SkyblockAddonsCompat.translateTabLine(line, true));
		assertEquals(line, SkyblockAddonsCompat.translateTabLine(line, false));
	}
}
