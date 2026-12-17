package ru.skytranslate.mc.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/**
 * Поле ввода в стиле Skyblocker: тёмный прямоугольник с тонкой рамкой, без ванильной «ванночки».
 *
 * <p>Ванильный EditBox без рамки рисует текст вплотную к верхнему краю, поэтому сам виджет
 * занимает внутреннюю область (на 6 px правее и уже внешней рамки), а текст/курсор/подсказка
 * сдвигаются вниз на 6 px через матрицу отрисовки. Внешний прямоугольник (рамка и область
 * клика) хранится отдельно; {@link #isMouseOver(double, double)} учитывает его целиком.</p>
 */
public final class StyledEditBox extends EditBox {
	private static final int PAD_X = 6;
	private static final int PAD_Y = 6;

	private int outerX, outerY, outerW, outerH;

	public StyledEditBox(Font font, int x, int y, int width, int height, Component title) {
		super(font, x, y, width, height, title);
		setBordered(false);
		setTextShadow(false);
		setTextColor(Theme.TEXT);
		this.outerX = x;
		this.outerY = y;
		this.outerW = width;
		this.outerH = height;
	}

	/** Задать внешний прямоугольник поля (рамка и зона клика); внутренний виджет — с отступами. */
	public void setOuterRect(int x, int y, int width, int height) {
		this.outerX = x;
		this.outerY = y;
		this.outerW = Math.max(20, width);
		this.outerH = Math.max(12, height);
	}

	public int outerX() { return outerX; }
	public int outerY() { return outerY; }
	public int outerW() { return outerW; }
	public int outerH() { return outerH; }

	public boolean contains(double mx, double my) {
		return mx >= outerX && mx < outerX + outerW && my >= outerY && my < outerY + outerH;
	}

	@Override
	public boolean isMouseOver(double mx, double my) {
		return isActive() && contains(mx, my);
	}

	@Override
	public void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		boolean focused = isFocused();
		boolean hover = contains(mouseX, mouseY);
		g.fill(outerX, outerY, outerX + outerW, outerY + outerH, Theme.FIELD_BG);
		int border = focused ? Theme.FIELD_BORDER_FOCUS : (hover ? Theme.FIELD_BORDER_HOVER : Theme.FIELD_BORDER);
		g.fill(outerX, outerY, outerX + outerW, outerY + 1, border);
		g.fill(outerX, outerY + outerH - 1, outerX + outerW, outerY + outerH, border);
		g.fill(outerX, outerY, outerX + 1, outerY + outerH, border);
		g.fill(outerX + outerW - 1, outerY, outerX + outerW, outerY + outerH, border);
		// Текст, курсор, выделение и подсказка рисуются с тем же сдвигом, что и внутренний виджет.
		g.pose().pushMatrix();
		g.pose().translate(0.0f, (float) PAD_Y);
		super.extractWidgetRenderState(g, mouseX, mouseY, delta);
		g.pose().popMatrix();
	}
}
