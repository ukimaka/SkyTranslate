package ru.skytranslate.mc;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

/**
 * Преобразование legacy-строк с §-кодами в Component и обратно.
 * Нужно для совместимости с модами (SkyblockAddons), которые хранят строки Tab-листа
 * уже как §-форматированный текст, а не как Component.
 *
 * <p>При обратной сборке используется только стандартная палитра ChatFormatting (16 цветов):
 * Minecraft-овский legacy-парсер не понимает §x-HEX, поэтому нестандартный RGB округляется
 * до ближайшего стандартного цвета, а не ломает отображение.</p>
 */
public final class LegacyText {
	private LegacyText() {}

	private static final char[] CODES = {'0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'};
	private static final int[] RGB = {
			0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
			0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF
	};

	/** Разобрать строку с §-кодами в Component со стилями (неизвестные коды отбрасываются). */
	public static Component fromLegacy(String legacy) {
		if (legacy == null) return Component.empty();
		try {
			MutableComponent root = Component.empty();
			for (ComponentTranslator.Run run : ComponentTranslator.flatten(Component.literal(legacy))) {
				if (run.text() == null || run.text().isEmpty()) continue;
				root.append(Component.literal(run.text()).setStyle(run.style() == null ? Style.EMPTY : run.style()));
			}
			return root;
		} catch (Throwable t) {
			return Component.literal(legacy);
		}
	}

	/** Собрать Component обратно в строку с §-кодами (цвет + жирный/курсив/подчёркивание/зачёркивание). */
	public static String toLegacy(Component c) {
		if (c == null) return "";
		try {
			StringBuilder b = new StringBuilder();
			for (ComponentTranslator.Run run : ComponentTranslator.flatten(c)) {
				String text = run.text();
				if (text == null || text.isEmpty()) continue;
				Style st = run.style() == null ? Style.EMPTY : run.style();
				b.append('\u00a7').append('r');
				if (st.getColor() != null) b.append('\u00a7').append(nearestColorCode(st.getColor().getValue()));
				if (st.isBold()) b.append("\u00a7l");
				if (st.isItalic()) b.append("\u00a7o");
				if (st.isUnderlined()) b.append("\u00a7n");
				if (st.isStrikethrough()) b.append("\u00a7m");
				if (st.isObfuscated()) b.append("\u00a7k");
				b.append(text.replace("\u00a7", ""));
			}
			return b.toString();
		} catch (Throwable t) {
			return c.getString();
		}
	}

	private static char nearestColorCode(int rgb) {
		int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, bl = rgb & 0xFF;
		int best = 15;
		long bestDist = Long.MAX_VALUE;
		for (int i = 0; i < RGB.length; i++) {
			int cr = (RGB[i] >> 16) & 0xFF, cg = (RGB[i] >> 8) & 0xFF, cb = RGB[i] & 0xFF;
			long dr = r - cr, dg = g - cg, db = bl - cb;
			long dist = dr * dr + dg * dg + db * db;
			if (dist < bestDist) { bestDist = dist; best = i; }
		}
		return CODES[best];
	}
}
