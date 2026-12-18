package ru.skytranslate.mc;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.junit.jupiter.api.Test;
import ru.skytranslate.core.text.StyleMarkup;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Стилевая разметка: маркеры ⟦sN⟧…⟦/sN⟧ идут через LLM и дают точные цвета без угадывания. */
class StyleMarkupTest {
	private static List<Component> lines(String... s) {
		List<Component> out = new ArrayList<>();
		for (String x : s) out.add(Component.literal(x));
		return out;
	}

	private static int colorAt(Component c, String word) {
		String plain = ComponentTranslator.plain(c);
		int at = plain.indexOf(word);
		assertTrue(at >= 0, "нет " + word + " в " + plain);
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

	private static int colorOfAll(Component c, String word) {
		String plain = ComponentTranslator.plain(c);
		int at = plain.indexOf(word);
		assertTrue(at >= 0, "нет " + word + " в " + plain);
		int[] cols = new int[plain.length()];
		int pos = 0;
		for (ComponentTranslator.Run r : ComponentTranslator.flatten(c)) {
			int col = r.style().getColor() == null ? -1 : r.style().getColor().getValue();
			for (int i = 0; i < r.text().length() && pos < cols.length; i++) cols[pos++] = col;
		}
		for (int i = at; i < at + word.length(); i++) assertEquals(cols[at], cols[i], "цвет буквы слова " + word + ": " + plain);
		return cols[at];
	}

	@Test
	void markersCarryExactColorsAndIcons() {
		List<Component> orig = lines("§7Deal §c+150% \ue050 Damage §7against wolves");
		var md = ComponentTranslator.encodeMarkup(orig);
		assertNotNull(md);
		String tr = "⟦s0⟧Наносит ⟦/s0⟧⟦s1⟧+150% ⟦i0⟧ урона⟦/s1⟧⟦s2⟧ волкам.⟦/s2⟧";
		assertTrue(StyleMarkup.validate(md.markup(), tr));
		Component out = ComponentTranslator.decodeMarkupLine(tr, md.styles(), md.icons(), false, null);
		assertEquals(0xAAAAAA, colorOfAll(out, "Наносит"));
		assertEquals(0xFF5555, colorOfAll(out, "+150%"));
		assertEquals(0xFF5555, colorOfAll(out, "\ue050"));
		assertEquals(0xFF5555, colorOfAll(out, "урона"));
		assertEquals(0xAAAAAA, colorOfAll(out, "волкам"));
		assertFalse(StyleMarkup.validate(md.markup(), tr.replace("⟦i0⟧", "")), "потерянная иконка — ошибка");
		assertFalse(StyleMarkup.validate(md.markup(), tr.replace("⟦s2⟧", "")), "сломанный маркер — ошибка");
		assertFalse(StyleMarkup.validate(md.markup(), tr.replace("⟦i0⟧", "⟦i0⟧⟦i0⟧")), "дубль иконки — ошибка");
	}

	@Test
	void paragraphMarkersGiveWoodlandPhraseGreenWithLeafBeforeIt() {
		List<Component> orig = lines(
				"§7Increases damage dealt to §2\ue086",
				"§2Woodland§7 mobs by §a30%§7.");
		var md = ComponentTranslator.encodeMarkup(orig);
		assertNotNull(md);
		String tr = "⟦s0⟧Увеличивает урон по ⟦/s0⟧⟦s1⟧⟦i0⟧ лесным мобам⟦/s1⟧⟦s2⟧ на ⟦/s2⟧⟦s3⟧30%⟦/s3⟧⟦s4⟧.⟦/s4⟧";
		assertTrue(StyleMarkup.validate(md.markup(), tr), md.markup());
		List<Component> out = ComponentTranslator.decodeMarkupParagraph(tr, md.styles(), md.icons(), orig, false, null);
		String all = out.stream().map(Component::getString).reduce((a, b) -> a + "\n" + b).orElse("");
		assertEquals("Увеличивает урон по \ue086\nлесным мобам на 30%.", all);
		MutableComponent flat = Component.empty();
		for (Component c : out) flat.append(c);
		assertEquals(0x00AA00, colorOfAll(flat, "\ue086"));
		assertEquals(0x00AA00, colorOfAll(flat, "лесным"));
		assertEquals(0x00AA00, colorOfAll(flat, "мобам"));
		assertTrue(all.indexOf('\ue086') < all.indexOf("лесным"));
	}

	@Test
	void lassoPrepositionStaysGrayAndShardsGreen() {
		List<Component> orig = lines(
				"§7Grants §d+5\ue05b Hunting Fortune §7on",
				"§2Forest Shards §7caught with this Lasso.");
		var md = ComponentTranslator.encodeMarkup(orig);
		assertNotNull(md);
		String tr = "⟦s0⟧Даёт ⟦/s0⟧⟦s1⟧+5⟦i0⟧ удачи охотника⟦/s1⟧⟦s2⟧ при поимке\n⟦/s2⟧⟦s3⟧лесных осколков ⟦/s3⟧⟦s4⟧этим лассо.⟦/s4⟧";
		assertTrue(StyleMarkup.validate(md.markup(), tr), md.markup());
		List<Component> out = ComponentTranslator.decodeMarkupParagraph(tr, md.styles(), md.icons(), orig, false, null);
		MutableComponent flat = Component.empty();
		for (Component c : out) flat.append(c);
		assertEquals(0xFF55FF, colorOfAll(flat, "\ue05b"));
		assertEquals(0xFF55FF, colorOfAll(flat, "удачи"));
		assertEquals(0xAAAAAA, colorOfAll(flat, "при"));
		assertEquals(0x00AA00, colorOfAll(flat, "лесных"));
		assertEquals(0x00AA00, colorOfAll(flat, "осколков"));
	}

	@Test
	void enchantCommasKeepTheirOwnColorExact() {
		List<Component> orig = lines("§9Lethality V§9, §9Looting VI§6, §9Scavenger IV");
		var md = ComponentTranslator.encodeMarkup(orig);
		assertNotNull(md);
		String tr = "⟦s0⟧Смертоносность V, Добыча VI⟦/s0⟧⟦s1⟧, ⟦/s1⟧⟦s2⟧Нажива IV⟦/s2⟧";
		assertTrue(StyleMarkup.validate(md.markup(), tr), md.markup());
		Component out = ComponentTranslator.decodeMarkupLine(tr, md.styles(), md.icons(), false, null);
		String t = out.getString();
		int c1 = t.indexOf(','), c2 = t.indexOf(',', c1 + 1);
		assertEquals(0x5555FF, colorAtIndex(out, c1));
		assertEquals(0xFFAA00, colorAtIndex(out, c2));
	}

	private static int colorAtIndex(Component c, int idx) {
		int pos = 0;
		for (ComponentTranslator.Run r : ComponentTranslator.flatten(c)) {
			if (idx >= pos && idx < pos + r.text().length()) return r.style().getColor().getValue();
			pos += r.text().length();
		}
		return -1;
	}
	@Test
	void lostIconIsRepairedInsideItsSpanWithoutLeavingEnglish() {
		List<Component> orig = lines(
				"§7Gives a chance to drop §aSludge Juice",
				"§7when mining in the \ue067 §2Jungle §7of the \ue067",
				"§5Crystal Hollows§7.");
		var md = ComponentTranslator.encodeMarkup(orig);
		assertNotNull(md);
		// Модель иногда теряет вторую иконку в s4, сливая фрагменты:
		String broken = "⟦s0⟧Даёт шанс выпадения ⟦/s0⟧⟦s1⟧Сока из ила\n⟦/s1⟧⟦s2⟧при добыче в ⟦i0⟧ ⟦/s2⟧⟦s3⟧Джунглях ⟦/s3⟧⟦s4⟧Кристальных пещер⟦/s4⟧⟦s5⟧.⟦/s5⟧⟦s6⟧⟦/s6⟧";
		assertFalse(StyleMarkup.validate(md.markup(), broken));
		String repaired = StyleMarkup.repairIcons(md.markup(), broken);
		assertNotNull(repaired);
		assertTrue(StyleMarkup.validate(md.markup(), repaired), repaired);
		List<Component> out = ComponentTranslator.decodeMarkupParagraph(repaired, md.styles(), md.icons(), orig, false, null);
		String all = out.stream().map(Component::getString).reduce("", String::concat);
		assertEquals(2, all.chars().filter(ch -> ch == 0xE067).count(), "обе иконки на месте");
	}
}
