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
	 * Тумблер: тёмная дорожка 48×8 с тремя тиками, цветной бегунок 9×12 с тёмной рамкой
	 * и маленькой тенью. Выключен — красный бегунок слева; включён — зелёный справа и
	 * зелёная заливка до края дорожки. Рисуется в прямоугольнике 48×14.
	 */
	public static void toggle(GuiGraphicsExtractor g, int x, int y, boolean on, boolean hover) {
		int ty = y + 3;
		g.fill(x, ty, x + TOGGLE_W, ty + 8, 0xFF151517);
		g.fill(x + 1, ty + 1, x + TOGGLE_W - 1, ty + 7, 0xFF282828);
		for (int tx : new int[]{11, 23, 35}) {
			g.fill(x + tx, ty + 2, x + tx + 1, ty + 6, 0xFF151517);
		}
		int knobX = on ? x + 36 : x + 2;
		if (on) {
			g.fill(x + 45, ty + 2, x + 47, ty + 6, hover ? 0xFF6AD95E : 0xFF5AC54F);
		} else {
			g.fill(x + 1, ty + 2, x + 2, ty + 6, hover ? 0xFFD93644 : 0xFFC42430);
		}
		// Тень под бегунком (один пиксель вправо-вниз), без полос над/под дорожкой.
		g.fill(knobX + 1, y + 2, knobX + 10, y + 14, 0xFF08080E);
		// Тёмная рамка бегунка.
		g.fill(knobX, y + 1, knobX + 9, y + 13, 0xFF15171D);
		int base = on ? (hover ? 0xFF6AD95E : 0xFF5AC54F) : (hover ? 0xFFD93644 : 0xFFC42430);
		int light = on ? 0xFF93EE86 : 0xFFEE606B;
		int dark = on ? 0xFF33984B : 0xFF8B1E2B;
		g.fill(knobX + 1, y + 2, knobX + 8, y + 12, base);
		g.fill(knobX + 1, y + 2, knobX + 8, y + 3, light);
		g.fill(knobX + 1, y + 11, knobX + 8, y + 12, dark);
	}

	/**
	 * Дорожка слайдера с тиками, заполнением слева до бегунка и квадратным бегунком.
	 * Рисуется в прямоугольнике шириной trackW и высотой 16.
	 */
	public static void sliderTrack(GuiGraphicsExtractor g, int x, int y, int trackW, double t, boolean hover, boolean dragging) {
		t = Math.max(0.0, Math.min(1.0, t));
		int ty = y + 4;
		g.fill(x, ty, x + trackW, ty + 8, 0xFF151517);
		g.fill(x + 1, ty + 1, x + trackW - 1, ty + 7, 0xFF282828);
		int knobX = x + (int) Math.round((trackW - 9) * t);
		int fillRight = Math.max(x + 1, Math.min(x + trackW - 1, knobX + 4));
		int fill = (hover || dragging) ? 0xFF45C4DC : 0xFF2F9FB5;
		g.fill(x + 1, ty + 1, fillRight, ty + 7, fill);
		for (int i = 1; i < 8; i++) {
			int tx = x + 1 + (int) Math.round((trackW - 2) * (i / 8.0));
			g.fill(tx, ty + 2, tx + 1, ty + 6, 0xFF151517);
		}
		g.fill(knobX + 1, y + 2, knobX + 10, y + 16, 0xFF08080E);
		g.fill(knobX, y + 1, knobX + 9, y + 15, 0xFF15171D);
		int inner = (hover || dragging) ? 0xFFFFFFFF : 0xFFE8EAF0;
		g.fill(knobX + 1, y + 2, knobX + 8, y + 14, inner);
		g.fill(knobX + 1, y + 2, knobX + 8, y + 3, 0xFFFFFFFF);
		g.fill(knobX + 1, y + 13, knobX + 8, y + 14, 0xFFB8BCC8);
		if (dragging) {
			g.fill(knobX + 4, y + 5, knobX + 5, y + 11, Theme.CYAN_DARK);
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

	/** Иконка поиска (лупа) 16×16: кольцо и ручка. */
	public static void magnifier(GuiGraphicsExtractor g, int x, int y, boolean hover, boolean active) {
		int c = active ? Theme.CYAN : (hover ? 0xFFFFFFFF : 0xFFA8BFD2);
		int cx = x + 6, cy = y + 6;
		disc(g, cx, cy, 5, c);
		disc(g, cx, cy, 3, Theme.PANEL);
		for (int i = 0; i < 5; i++) {
			g.fill(x + 9 + i, y + 9 + i, x + 11 + i, y + 11 + i, c);
		}
	}

	/** Белая булавка-декор в верхней плашке. */
	public static void pin(GuiGraphicsExtractor g, int x, int y, int color) {
		g.fill(x + 2, y, x + 8, y + 1, color);
		g.fill(x + 1, y + 1, x + 9, y + 5, color);
		g.fill(x + 2, y + 5, x + 8, y + 6, color);
		g.fill(x + 4, y + 6, x + 6, y + 8, color);
		g.fill(x + 5, y + 8, x + 6, y + 12, color);
	}

	/** Зелёный кружок с белой галочкой-декор в верхней плашке. */
	public static void greenBadge(GuiGraphicsExtractor g, int x, int y) {
		int cx = x + 6, cy = y + 6;
		disc(g, cx, cy, 6, 0xFF3B9A47);
		disc(g, cx, cy, 5, 0xFF4CAF50);
		g.fill(x + 2, y + 6, x + 4, y + 8, 0xFFFFFFFF);
		g.fill(x + 4, y + 7, x + 6, y + 9, 0xFFFFFFFF);
		g.fill(x + 6, y + 6, x + 8, y + 8, 0xFFFFFFFF);
		g.fill(x + 8, y + 4, x + 10, y + 6, 0xFFFFFFFF);
	}
}
