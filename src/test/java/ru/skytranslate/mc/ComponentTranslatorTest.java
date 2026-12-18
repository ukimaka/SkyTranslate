package ru.skytranslate.mc;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Регрессии форматирования: цвета не должны «перемешиваться» внутри слов и терять
 * золотые/цветные названия, скобки, двоеточия и имена.
 */
class ComponentTranslatorTest {
	private static Style color(ChatFormatting f) { return Style.EMPTY.withColor(f); }

	private static MutableComponent prefix() {
		MutableComponent m = Component.empty();
		m.append(Component.literal("[NPC] ").withStyle(color(ChatFormatting.YELLOW)));
		m.append(Component.literal("Penelope: ").withStyle(color(ChatFormatting.GOLD)));
		return m;
	}

	private record CharStyle(char ch, int color, String text) {}

	private static List<CharStyle> chars(Component c) {
		List<CharStyle> out = new ArrayList<>();
		for (ComponentTranslator.Run r : ComponentTranslator.flatten(c)) {
			for (int i = 0; i < r.text().length(); i++) {
				int col = r.style().getColor() == null ? -1 : r.style().getColor().getValue();
				out.add(new CharStyle(r.text().charAt(i), col, r.text()));
			}
		}
		return out;
	}

	/** Все буквы/цифры слова (без пунктуации по краям) должны иметь один цвет. */
	private static void assertWordColor(Component c, String word, int expectedColor) {
		String plain = ComponentTranslator.plain(c);
		int idx = -1;
		for (int from = 0; ; ) {
			int at = plain.indexOf(word, from);
			if (at < 0) break;
			boolean startOk = at == 0 || !Character.isLetterOrDigit(plain.charAt(at - 1));
			int end = at + word.length();
			boolean endOk = end >= plain.length() || !Character.isLetterOrDigit(plain.charAt(end));
			if (startOk && endOk) { idx = at; break; }
			from = at + 1;
		}
		assertTrue(idx >= 0, "нет слова '" + word + "' в: " + plain);
		for (CharStyle cs : chars(c).subList(idx, idx + word.length())) {
			if (Character.isLetterOrDigit(cs.ch()) || (cs.ch() == '!' && word.endsWith("!"))) {
				assertEquals(expectedColor, cs.color(), "цвет буквы '" + cs.ch() + "' в слове '" + word + "' (текст: " + plain + ")");
			}
		}
	}

	@Test
	void npcCoalMineKeepsDarkGrayWholeWords() {
		MutableComponent msg = prefix();
		msg.append(Component.literal("If you want to check it out for yourself, head down through the \u00a77\ue067 \u00a78Coal Mine\u00a7f.").withStyle(color(ChatFormatting.WHITE)));
		Component out = ComponentTranslator.rebuild(msg,
				"[NPC] Penelope: Если хочешь посмотреть всё сам, спустись через \ue067 Угольную шахту.", true, null);
		assertEquals("[NPC] Penelope: Если хочешь посмотреть всё сам, спустись через \ue067 Угольную шахту.", out.getString());
		assertWordColor(out, "Угольную", 0x555555);
		assertWordColor(out, "шахту", 0x555555);
		assertWordColor(out, "через", 0xFFFFFF);
	}

	@Test
	void npcGolemforgeKeepsOrangePhraseAndConjunction() {
		MutableComponent msg = prefix();
		msg.append(Component.literal("The \u00a77\ue067 \u00a76Golemforge \u00a7fand the \u00a77\ue067 \u00a76Deep Caverns \u00a7fhave been reworked!").withStyle(color(ChatFormatting.WHITE)));
		Component out = ComponentTranslator.rebuild(msg,
				"[NPC] Penelope: \ue067 Кузня големов и \ue067 Глубокие пещеры были переработаны!", true, null);
		assertWordColor(out, "Кузня", 0xFFAA00);
		assertWordColor(out, "големов", 0xFFAA00);
		assertWordColor(out, "и", 0xFFFFFF);
		assertWordColor(out, "Глубокие", 0xFFAA00);
		assertWordColor(out, "пещеры", 0xFFAA00);
	}

	/** Точные стили из NBT Final Destination Boots (NEU-репозиторий). */
	@Test
	void ferocityLineDoesNotMixColorsInsideWords() {
		Component orig = Component.literal("\u00a73\u204d \u00a7c+200\ue00b Ferocity \u00a77against Endermen");
		Component out = ComponentTranslator.rebuild(orig, "\u204d +200\ue00b Свирепость против Странников Края", true, null);
		assertWordColor(out, "Свирепость", 0xFF5555);
		assertWordColor(out, "против", 0xAAAAAA);
		assertWordColor(out, "Странников", 0xAAAAAA);
		assertWordColor(out, "Края", 0xAAAAAA);
		assertWordColor(out, "+200", 0xFF5555);
	}

	@Test
	void damageLineKeepsGreenNumberAndGrayTail() {
		Component orig = Component.literal("\u00a73\u204d \u00a7a+100% \u00a77damage against Endermen");
		Component out = ComponentTranslator.rebuild(orig, "\u204d +100% урона против Странников Края", true, null);
		assertWordColor(out, "+100%", 0x55FF55);
		assertWordColor(out, "урона", 0xAAAAAA);
		assertWordColor(out, "против", 0xAAAAAA);
		assertWordColor(out, "Странников", 0xAAAAAA);
		assertWordColor(out, "Края", 0xAAAAAA);
	}

	@Test
	void rebuildDoesNotFailWhenColorRunsOutnumberWords() {
		// Регрессия: IndexOutOfBoundsException в fillGapByRuns, из-за которой первая строка абзаца
		// (например, «Take 29.4% less damage from …») оставалась английской.
		Component orig = Component.empty()
				.append(Component.literal("Take ").withStyle(color(ChatFormatting.GRAY)))
				.append(Component.literal("29.4%").withStyle(color(ChatFormatting.GREEN)))
				.append(Component.literal(" less damage ").withStyle(color(ChatFormatting.GRAY)))
				.append(Component.literal("from ").withStyle(color(ChatFormatting.RED)))
				.append(Component.literal("X").withStyle(color(ChatFormatting.AQUA)));
		Component out = assertDoesNotThrow(() -> ComponentTranslator.rebuild(orig, "Получаемый 29.4% урон X", false, null));
		assertNotNull(out);
		assertEquals("Получаемый 29.4% урон X", out.getString());
		assertTrue(out.getString().contains("урон"), "перевод не должен теряться");
	}

	@Test
	void sidebarLeadingSpacesAndParagraphIndentSurvive() {
		Component ends = Component.literal(" Ends In: 28h");
		Component out = ComponentTranslator.rebuild(ends, "Окончание через: 28 ч", false, null);
		assertNotNull(out);
		assertEquals(" Окончание через: 28 ч", out.getString(), "абзацный отступ «Окончания» не должен пропадать");
		Component lvl = Component.literal("  Lvl. 98 (29.9%)");
		assertEquals("  Ур. 98 (29.9%)", ComponentTranslator.rebuild(lvl, "Ур. 98 (29.9%)", false, null).getString());
		Component candy = Component.literal(" 0 Green, 0 Purple (0 pts.)");
		assertEquals(" 0 зелёных, 0 фиолетовых (0 очк.)", ComponentTranslator.rebuild(candy, "0 зелёных, 0 фиолетовых (0 очк.)", false, null).getString());
		Component date = Component.literal("12/18/2026 m8AW");
		assertEquals("12/18/2026 m8AW", date.getString());
	}

	@Test
	void heldItemLabelColonKeepsGold() {
		MutableComponent orig = Component.empty();
		orig.append(Component.literal("Held Item: ").withStyle(color(ChatFormatting.GOLD)));
		orig.append(Component.literal("Spooky Cupcake").withStyle(color(ChatFormatting.GREEN)));
		Component out = ComponentTranslator.rebuild(orig, "Предмет в руке: Бу! Кекс", true, null);
		assertWordColor(out, "Предмет", 0xFFAA00);
		assertWordColor(out, "руке", 0xFFAA00);
		assertWordColor(out, "Бу", 0x55FF55);
		assertWordColor(out, "Кекс", 0x55FF55);
	}

	@Test
	void petLineKeepsBracketsAndNameColor() {
		MutableComponent orig = Component.empty();
		orig.append(Component.literal("Pet: ").withStyle(color(ChatFormatting.GRAY)));
		orig.append(Component.literal("[").withStyle(color(ChatFormatting.DARK_GRAY)));
		orig.append(Component.literal("Lvl 98").withStyle(color(ChatFormatting.GREEN)));
		orig.append(Component.literal("] ").withStyle(color(ChatFormatting.DARK_GRAY)));
		orig.append(Component.literal("Enderman").withStyle(color(ChatFormatting.DARK_PURPLE)));
		Component out = ComponentTranslator.rebuild(orig, "Питомец: [Ур. 98] Эндермен", true, null);
		assertEquals("Питомец: [Ур. 98] Эндермен", out.getString());
		assertWordColor(out, "Питомец", 0xAAAAAA);
		assertWordColor(out, "Эндермен", 0xAA00AA);
		List<CharStyle> cs = chars(out);
		int bracketOpen = out.getString().indexOf('['), bracketClose = out.getString().indexOf(']');
		assertEquals(0x555555, cs.get(bracketOpen).color(), "открывающая скобка");
		assertEquals(0x555555, cs.get(bracketClose).color(), "закрывающая скобка");
	}

	@Test
	void goldenEnchantNameFromSkyHanniStyleIsPreserved() {
		// Как отдаёт SkyHanni EnchantParser: имя зачарования золотое, описание серое.
		MutableComponent orig = Component.empty();
		orig.append(Component.literal("Growth V").withStyle(color(ChatFormatting.GOLD)));
		orig.append(Component.literal("\nGrants +75 \ue010 Health.").withStyle(color(ChatFormatting.GRAY)));
		Component out = ComponentTranslator.rebuild(orig, "Живучесть V\nДаёт +75 \ue010 Здоровья.", true, null);
		List<CharStyle> cs = chars(out);
		for (int i = 0; i < "Живучесть V".length(); i++) assertEquals(0xFFAA00, cs.get(i).color(), "золотое имя зачарования");
	}

	/** Точная строка NBT MEDIUM_DOLPHIN_CHARM: границы цветовых блоков должны идти по словам, а не по длине. */
	@Test
	void colorRunBoundariesFollowWordsNotCharacterLength() {
		Component orig = Component.literal("§7Use at §bKat §7to upgrade §eDolphin Pets");
		Component out = ComponentTranslator.rebuild(orig, "Использовать у Кат для прокачки Дельфиньих питомцев", true, null);
		assertWordColor(out, "Использовать", 0xAAAAAA);
		assertWordColor(out, "у", 0xAAAAAA);
		assertWordColor(out, "Кат", 0x55FFFF);
		assertWordColor(out, "для", 0xAAAAAA);
		assertWordColor(out, "прокачки", 0xAAAAAA);
		assertWordColor(out, "Дельфиньих", 0xFFFF55);
		assertWordColor(out, "питомцев", 0xFFFF55);
	}

	/** Точная строка NBT BLUERTOOTH_RING: «урона» красное вместе с числом, «к бонусу» серое. */
	@Test
	void statWordsKeepNumberColorAndFollowingWordsStayGray() {
		Component orig = Component.literal("§7Adds §c+4\ue050 Damage §7to the bonus of");
		Component out = ComponentTranslator.rebuild(orig, "Даёт +4\ue050 урона к бонусу", true, null);
		assertWordColor(out, "+4", 0xFF5555);
		assertWordColor(out, "урона", 0xFF5555);
		assertWordColor(out, "к", 0xAAAAAA);
		assertWordColor(out, "бонусу", 0xAAAAAA);
	}
}
