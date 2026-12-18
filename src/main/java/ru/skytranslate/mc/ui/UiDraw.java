package ru.skytranslate.mc.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Примитивы отрисовки в стиле Skyblocker: тумблеры с «рисками» и квадратным бегунком,
 * слайдеры с заполнением, плоские кнопки с тонкой рамкой, пиксельные иконки.
 * Никаких «пилюль» и лишних полос вокруг бегунков: только дорожка, тики и бегунок.
 */
public final class UiDraw {
	private UiDraw() {}

	public static final int TOGGLE_W = 48;
	public static final int TOGGLE_H = 14;
	public static final int SLIDER_TRACK_W = 112;
	public static final int SLIDER_H = 16;

	public static int mix(int a, int b, float t) {
		t = Math.max(0f, Math.min(1f, t));
		int aa = (a >>> 24) & 0xFF, ar = (a >>> 16) & 0xFF, ag = (a >>> 8) & 0xFF, ab = a & 0xFF;
		int ba = (b >>> 24) & 0xFF, br = (b >>> 16) & 0xFF, bg = (b >>> 8) & 0xFF, bb = b & 0xFF;
		int ra = Math.round(aa + (ba - aa) * t);
		int rr = Math.round(ar + (br - ar) * t);
		int rg = Math.round(ag + (bg - ag) * t);
		int rb = Math.round(ab + (bb - ab) * t);
		return (ra << 24) | (rr << 16) | (rg << 8) | rb;
	}

	public static String trim(Font font, String s, int maxW) {
		if (s == null) return "";
		if (maxW <= 0) return "";
		if (font.width(s) <= maxW) return s;
		String t = s;
		while (t.length() > 1 && font.width(t + "…") > maxW) t = t.substring(0, t.length() - 1);
		return t + "…";
	}

	private static void disc(GuiGraphicsExtractor g, int cx, int cy, int r, int color) {
		for (int dy = -r; dy <= r; dy++) {
			int half = (int) Math.sqrt(r * r - dy * dy);
			g.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, color);
		}
	}

	/**
	 * Тумблер 48×14 в точности по палитре MoulConfig (bar.png / toggle_on.png / toggle_off.png):
	 * тёмная дорожка #282828 с рамкой #151517, тенью #09090b и тремя насечками; бегунок 8×14
	 * (видимая часть 12×14 с прозрачными полями) с ходом 0..36: зелёный #5ac54f/#33984b — вкл,
	 * красный #c42430/#891e2b — выкл.
	 */
	public static void toggle(GuiGraphicsExtractor g, int x, int y, boolean on, boolean hover) {
		toggleAnimated(g, x, y, hover, on ? 1f : 0f);
	}

	/**
	 * Тумблер с плавным ходом бегунка: progress 0 — выключен (бегунок слева, красный),
	 * 1 — включён (справа, зелёный). Промежуточные значения едут 0..36 px и плавно
	 * перекрашивают бегунок красный↔зелёный; дорожка и насечки те же, что у {@link #toggle}.
	 */
	public static void toggleAnimated(GuiGraphicsExtractor g, int x, int y, boolean hover, float progress) {
		float p = Math.max(0f, Math.min(1f, progress));
		// Дорожка: видимая часть y+2..y+12.
		g.fill(x, y + 2, x + 48, y + 3, 0xFF151517);
		g.fill(x, y + 3, x + 1, y + 10, 0xFF151517);
		g.fill(x + 47, y + 3, x + 48, y + 10, 0xFF151517);
		g.fill(x + 1, y + 3, x + 47, y + 10, 0xFF282828);
		for (int tx : new int[]{11, 23, 35}) g.fill(x + tx, y + 4, x + tx + 1, y + 9, 0xFF151517);
		g.fill(x, y + 10, x + 48, y + 11, 0xFF151517);
		g.fill(x, y + 11, x + 48, y + 12, 0xFF09090b);
		// Бегунок 12×14: 2 px прозрачных полей с боков, видимая часть 8×14; ход 0..36 px.
		int kx = x + 2 + Math.round(36f * p);
		int base = mix(0xFF891e2b, 0xFF33984b, p);
		int light = mix(0xFFc42430, 0xFF5ac54f, p);
		if (hover) {
			base = mix(base, 0xFFFFFFFF, 0.10f);
			light = mix(light, 0xFFFFFFFF, 0.18f);
		}
		g.fill(kx, y, kx + 8, y + 1, 0xFF151517);
		g.fill(kx, y + 1, kx + 1, y + 2, 0xFF151517);
		g.fill(kx + 1, y + 1, kx + 7, y + 2, base);
		g.fill(kx + 7, y + 1, kx + 8, y + 2, 0xFF151517);
		g.fill(kx, y + 2, kx + 1, y + 12, 0xFF151517);
		g.fill(kx + 7, y + 2, kx + 8, y + 12, 0xFF151517);
		g.fill(kx + 1, y + 2, kx + 7, y + 12, base);
		g.fill(kx + 2, y + 2, kx + 6, y + 12, light);
		g.fill(kx, y + 12, kx + 8, y + 13, 0xFF151517);
		g.fill(kx, y + 13, kx + 8, y + 14, 0xFF09090b);
	}

	/**
	 * Слайдер 40×16 по палитре MoulConfig: тёмная дорожка #282828/#353535 с рамкой #151517,
	 * 4 деления, зелёный бегунок 8×16 (#5ac54f/#33984b). trackW — ширина дорожки (обычно 40).
	 * Значение рисуется отдельно слева от дорожки.
	 */
	public static void sliderTrack(GuiGraphicsExtractor g, int x, int y, int trackW, double t, boolean hover, boolean dragging) {
		t = Math.max(0.0, Math.min(1.0, t));
		int w = Math.max(24, trackW);
		int knobX = x + (int) Math.round((w - 8) * t);
		// Дорожка: видимая часть y+4..y+12.
		g.fill(x, y + 4, x + w, y + 5, 0xFF151517);
		g.fill(x, y + 5, x + 1, y + 10, 0xFF151517);
		g.fill(x + w - 1, y + 5, x + w, y + 10, 0xFF151517);
		g.fill(x + 1, y + 5, x + w - 1, y + 10, 0xFF282828);
		int fillRight = Math.max(x + 1, Math.min(x + w - 1, knobX + 4));
		g.fill(x + 1, y + 5, fillRight, y + 10, 0xFF353535);
		// 4 деления (насечки 2×4).
		for (int i = 1; i < 4; i++) {
			int tx = x + (int) Math.round(w * (i / 4.0));
			int tc = tx <= fillRight ? 0xFF282828 : 0xFF353535;
			g.fill(tx, y + 6, tx + 2, y + 10, tc);
		}
		g.fill(x, y + 10, x + w, y + 11, 0xFF151517);
		g.fill(x, y + 11, x + w, y + 12, 0xFF09090b);
		// Бегунок 8×16.
		g.fill(knobX, y, knobX + 8, y + 15, 0xFF151517);
		g.fill(knobX + 2, y + 1, knobX + 6, y + 14, 0xFF33984b);
		g.fill(knobX + 3, y + 2, knobX + 5, y + 13, hover || dragging ? 0xFF7BE06E : 0xFF5ac54f);
		g.fill(knobX, y + 15, knobX + 8, y + 16, 0xFF09090b);
	}

	/** Классическая «каменная» кнопка Minecraft 48×16: #c6c6c6, чёрная рамка, белый верх/лево, #585658 низ/право, тёмный текст #303030. */
	public static void classicButton(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, String label, boolean hover) {
		g.fill(x, y, x + w, y + h, 0xFF000000);
		int body = hover ? 0xFFD8D8D8 : 0xFFC6C6C6;
		g.fill(x + 1, y + 1, x + w - 1, y + h - 1, body);
		g.fill(x + 1, y + 1, x + w - 1, y + 2, 0xFFFFFFFF);
		g.fill(x + 1, y + 1, x + 2, y + h - 1, 0xFFFFFFFF);
		g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, 0xFF585658);
		g.fill(x + w - 2, y + 1, x + w - 1, y + h - 1, 0xFF585658);
		String l = trim(font, label == null ? "" : label, w - 8);
		g.text(font, l, x + (w - font.width(l)) / 2, y + (h - 8) / 2, hover ? 0xFF1E1E1E : 0xFF303030, false);
	}

	/** Треугольник аккордеона (7–8 px): вниз — раскрыт, вправо — свёрнут; как drawOpenCloseTriangle в MoulConfig. */
	public static void triangle(GuiGraphicsExtractor g, int x, int y, int size, boolean open, int color) {
		if (open) {
			for (int r = 0; r < size; r++) {
				int inset = r / 2;
				g.fill(x + inset, y + r, x + size - inset, y + r + 1, color);
			}
		} else {
			for (int r = 0; r < size; r++) {
				double dist = Math.abs(r - (size - 1) / 2.0);
				int wd = (int) Math.round((1.0 - dist / (size / 2.0)) * size);
				wd = Math.max(1, Math.min(size, wd));
				g.fill(x, y + r, x + wd, y + r + 1, color);
			}
		}
	}

	/** Фон кнопки в стиле Skyblocker: прямоугольник, тонкая рамка, лёгкий блик сверху. */
	public static void buttonBg(GuiGraphicsExtractor g, int x, int y, int w, int h, int style, boolean hover) {
		int bg;
		int border;
		switch (style) {
			case 1 -> {
				bg = hover ? 0xFF356C7A : 0xFF2B5560;
				border = hover ? 0xFF7FE0F2 : 0xFF55C8DC;
			}
			case 2 -> {
				bg = hover ? 0xFF479652 : 0xFF3B7D46;
				border = hover ? 0xFF7FE070 : 0xFF5AC54F;
			}
			case 3 -> {
				bg = hover ? 0xFF6D3A42 : 0xFF5A2F36;
				border = hover ? 0xFFD47A83 : 0xFFA3525C;
			}
			default -> {
				bg = hover ? 0xFF34343F : 0xFF2A2A33;
				border = hover ? 0xFF6A6A80 : 0xFF4A4A58;
			}
		}
		g.fill(x, y, x + w, y + h, bg);
		g.fill(x, y, x + w, y + 1, border);
		g.fill(x, y + h - 1, x + w, y + h, border);
		g.fill(x, y, x + 1, y + h, border);
		g.fill(x + w - 1, y, x + w, y + h, border);
		g.fill(x + 1, y + 1, x + w - 1, y + 2, mix(bg, 0xFFFFFFFF, 0.10f));
	}

	public static int buttonTextColor(int style) {
		return switch (style) {
			case 1 -> 0xFFEAFFFF;
			case 2 -> 0xFFFFFFFF;
			case 3 -> 0xFFFFE8EA;
			default -> 0xFFE8E8EE;
		};
	}

	public static void button(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, String label, int style, boolean hover) {
		buttonBg(g, x, y, w, h, style, hover);
		String l = trim(font, label == null ? "" : label, w - 10);
		g.text(font, l, x + (w - font.width(l)) / 2, y + (h - 8) / 2, buttonTextColor(style), false);
	}

	/** Треугольник-стрелка 5×5: вниз — раскрыто, вправо — свёрнуто. */
	public static void chevron(GuiGraphicsExtractor g, int x, int y, boolean down, int color) {
		if (down) {
			g.fill(x, y, x + 5, y + 1, color);
			g.fill(x + 1, y + 1, x + 4, y + 2, color);
			g.fill(x + 2, y + 2, x + 3, y + 3, color);
		} else {
			g.fill(x, y, x + 1, y + 5, color);
			g.fill(x + 1, y + 1, x + 2, y + 4, color);
			g.fill(x + 2, y + 2, x + 3, y + 3, color);
		}
	}

	/** Маленькая стрелка вниз 5×3 для выпадающих списков. */
	public static void chevronDown(GuiGraphicsExtractor g, int x, int y, int color) {
		g.fill(x, y, x + 5, y + 1, color);
		g.fill(x + 1, y + 1, x + 4, y + 2, color);
		g.fill(x + 2, y + 2, x + 3, y + 3, color);
	}

	/**
	 * Цветная пиксельная лупа как в Skyblocker: голубое стекло с бликами, тёмная окантовка
	 * и золотая ручка вниз-влево. Размер 18×18; при наведении или открытом поиске
	 * подсвечивается прямоугольной подложкой.
	 */
	public static void magnifier(GuiGraphicsExtractor g, int x, int y, boolean hover, boolean active) {
		if (hover || active) {
			int bg = active ? 0xFF2A2A35 : 0xFF26262F;
			int bd = active ? Theme.CYAN : 0xFF45455A;
			g.fill(x - 3, y - 2, x + 21, y + 20, bg);
			g.fill(x - 3, y - 2, x + 21, y - 1, bd);
			g.fill(x - 3, y + 19, x + 21, y + 20, bd);
			g.fill(x - 3, y - 2, x - 2, y + 20, bd);
			g.fill(x + 20, y - 2, x + 21, y + 20, bd);
		}
		int dark = 0xFF17171D;
		int gold = hover ? 0xFFD9A94A : 0xFFB8862F;
		int goldLight = hover ? 0xFFF2CC72 : 0xFFD9A94A;
		// Золотая ручка: сначала тёмная окантовка, затем золото с бликом.
		for (int i = 0; i <= 5; i++) {
			int hx = x + 7 - i, hy = y + 10 + i;
			g.fill(hx - 2, hy - 2, hx + 3, hy + 3, dark);
		}
		for (int i = 0; i <= 5; i++) {
			int hx = x + 7 - i, hy = y + 10 + i;
			g.fill(hx - 1, hy - 1, hx + 2, hy + 2, gold);
			g.fill(hx - 1, hy - 1, hx + 1, hy, goldLight);
		}
		// Стекло: тёмная окантовка, голубой ободок, светлое стекло и белые блики.
		int cx = x + 11, cy = y + 6;
		disc(g, cx, cy, 6, dark);
		disc(g, cx, cy, 5, hover ? 0xFF8FD4E4 : 0xFF6FB8C9);
		disc(g, cx, cy, 4, 0xFFB9E8F4);
		disc(g, cx - 1, cy - 1, 2, 0xFFE9FBFF);
		g.fill(cx - 3, cy - 3, cx - 1, cy - 2, 0xFFFFFFFF);
		g.fill(cx - 2, cy - 2, cx, cy - 1, 0xFFFFFFFF);
		g.fill(cx + 1, cy + 1, cx + 3, cy + 2, 0xFFFFFFFF);
		g.fill(cx + 2, cy + 2, cx + 3, cy + 3, 0xFFFFFFFF);
	}

}
