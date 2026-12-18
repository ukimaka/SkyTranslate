package ru.skytranslate.mc;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Регрессии цветов в абзацах (реальные NBT + кэш LLM). */
class ParagraphColorTest {
	private static List<Component> lines(String... s) {
		List<Component> out = new ArrayList<>();
		for (String x : s) out.add(Component.literal(x));
		return out;
	}
	private static int colorOf(Component c, String word) {
		String plain = ComponentTranslator.plain(c);
		int at = plain.indexOf(word);
		assertTrue(at >= 0, "нет слова " + word + " в " + plain);
		int pos = 0;
		for (ComponentTranslator.Run r : ComponentTranslator.flatten(c)) {
			if (at >= pos && at < pos + r.text().length()) {
				assertNotNull(r.style().getColor(), "цвет " + word);
				return r.style().getColor().getValue();
			}
			pos += r.text().length();
		}
		return -1;
	}
	@Test
	void packMentalityKeepsMastiffPurple() {
		List<Component> out = ComponentTranslator.rebuildParagraph(lines(
				"§7Deal §c+150% \ue050 Damage §7against wolves",
				"§7when wearing a full set of §9Armor of",
				"§9the Pack§7, §5Mastiff Armor §7or §6Wolfhound",
				"§6Armor§7."),
				"Наносит +150% \ue050 урона волкам,\nесли надет полный комплект брони Стаи,\nброни мастифа или брони волкодава.", false, null);
		assertEquals(0xAA00AA, colorOf(out.get(2), "брони"));
		assertEquals(0x5555FF, colorOf(out.get(1), "брони"));
		assertEquals(0xFFAA00, colorOf(out.get(3), "волкодава"));
	}

	@Test
	void ragnarockKeepsIconColorAndStrengthRed() {
		List<Component> out = ComponentTranslator.rebuildParagraph(lines(
				"§7Begin a channel.",
				"§7After not taking damage for §a3s§7, gain §a1.5x §7this",
				"§7weapon's §c\ue00d Strength §7for §a10s§7."),
				"Начни канал.\nЕсли не получаешь урон в течение 3 с, получи 1.5x Силы этого\nоружия на 10 с.", false, null);
		assertEquals(0xFF5555, colorOf(out.get(1), "Силы"));
		String all = out.stream().map(Component::getString).reduce("", String::concat);
		assertEquals(1, all.chars().filter(ch -> ch == 0xE00D).count(), "иконка силы должна быть одна");
		Component iconLine = out.stream().filter(c -> c.getString().indexOf('\ue00d') >= 0).findFirst().orElseThrow();
		assertEquals(0xFF5555, colorOf(iconLine, "\ue00d"));
	}
	@Test
	void gemstoneGauntletKeepsPinkWordAndGrayComma() {
		List<Component> out = ComponentTranslator.rebuildParagraph(lines(
				"§7On §6Mining Islands§7, mobs hit by this Gauntlet will",
				"§7drop the same §dGemstones §7as your filled",
				"§7Gemstone Slots."),
				"На шахтёрских островах мобы, поражённые этой рукавицей,\nбудут ронять те же самоцветы, что и в твоих\nзаполненных слотах самоцветов.", false, null);
		assertEquals(0xFF55FF, colorOf(out.get(1), "самоцветы"));
		Component l1 = out.get(1);
		int comma = l1.getString().indexOf(',');
		assertEquals(0xAAAAAA, ComponentTranslator.flatten(l1).stream()
				.filter(r -> { int p = l1.getString().indexOf(r.text()); return comma >= p && comma < p + r.text().length(); })
				.findFirst().orElseThrow().style().getColor().getValue());
	}

	@Test
	void junglePickaxeColorsJungleGreen() {
		List<Component> out = ComponentTranslator.rebuildParagraph(lines(
				"§7Gives a chance to drop §aSludge Juice",
				"§7when mining in the \ue067 §2Jungle §7of the \ue067",
				"§5Crystal Hollows§7."),
				"Даёт шанс выпадения сока из ила\nпри добыче в \ue067 джунглях \ue067\nКристальных пещер.", false, null);
		assertEquals(0x00AA00, colorOf(out.get(1), "джунглях"));
		assertEquals(0xAA00AA, colorOf(out.get(2), "Кристальных"));
	}
	@Test
	void woodsplitterDoesNotDuplicateIcon() {
		List<Component> out = ComponentTranslator.rebuildParagraph(lines(
				"§7Increases damage dealt to §2\ue086",
				"§2Woodland§7 mobs by §a60%§7."),
				"Увеличивает урон по лесным мобам \ue086 на 60%.", false, null);
		String all = out.stream().map(Component::getString).reduce("", String::concat);
		assertEquals(1, all.chars().filter(ch -> ch == 0xE086).count(), "иконка листа одна");
		Component iconLine = out.stream().filter(c -> c.getString().indexOf('\ue086') >= 0).findFirst().orElseThrow();
		assertEquals(0x00AA00, colorOf(iconLine, "\ue086"));
		assertEquals(0x55FF55, colorOf(iconLine, "60%"));
	}

	@Test
	void backwaterBayouIsAllGreen() {
		List<Component> out = ComponentTranslator.rebuildParagraph(lines(
				"§7Talk to §2Roddy §7in the \ue067 §2Backwater",
				"§2Bayou §7to apply parts to this rod."),
				"Поговори с Родди в \ue067 Затоне\nна болотах, чтобы установить детали на эту удочку.", false, null);
		assertEquals(0x00AA00, colorOf(out.get(0), "Затоне"));
		assertEquals(0x00AA00, colorOf(out.get(1), "на"));
		assertEquals(0x00AA00, colorOf(out.get(1), "болотах"));
	}
}
