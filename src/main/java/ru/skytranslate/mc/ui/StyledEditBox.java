package ru.skytranslate.mc.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/**
 * Поле ввода в стиле Skyblocker: тёмный прямоугольник с тонкой рамкой, без ванильной «ванночки».
 *
 * <p>Стиль MoulConfig: чёрный фон, рамка 1 px (белая; в фокусе — #00FF00), текст с отступом 4 px
 * слева и по центру по вертикали. Внешний прямоугольник (рамка и область клика) хранится
 * отдельно; {@link #isMouseOver(double, double)} учитывает его целиком.</p>
 */
public final class StyledEditBox extends EditBox {
	private static final int PAD_X = 4;

	private int outerX, outerY, outerW, outerH;

	public StyledEditBox(Font font, int x, int y, int width, int height, Component title) {
		super(font, x, y, width, height, title);
		setBordered(false);
		setTextShadow(true);
		setTextColor(0xFFE0E0E0);
		this.outerX = x;
		this.outerY = y;
		this.outerW = width;
		this.outerH = height;
	}

	/**
	 * Установить значение так, чтобы поле показывало начало текста (курсор и прокрутка — в начале).
	 * Обычный {@link #setValue(String)} ставит курсор в конец и прокручивает длинный текст к концу.
	 */
	public void setValueFromStart(String value) {
		setValue(value == null ? "" : value);
		moveCursorToStart(false);
		setHighlightPos(0);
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
		// Поле как в MoulConfig: чёрный фон, рамка 1 px белая, в фокусе — #00FF00.
		g.fill(outerX, outerY, outerX + outerW, outerY + outerH, 0xFF000000);
		int border = isFocused() ? 0xFF00FF00 : 0xFFFFFFFF;
		g.fill(outerX, outerY, outerX + outerW, outerY + 1, border);
		g.fill(outerX, outerY + outerH - 1, outerX + outerW, outerY + outerH, border);
		g.fill(outerX, outerY, outerX + 1, outerY + outerH, border);
		g.fill(outerX + outerW - 1, outerY, outerX + outerW, outerY + outerH, border);
		// Текст/курсор/подсказка центрируются по вертикали внутри поля.
		int padY = Math.max(2, (outerH - 8) / 2);
		g.pose().pushMatrix();
		g.pose().translate(0.0f, (float) padY);
		super.extractWidgetRenderState(g, mouseX, mouseY, delta);
		g.pose().popMatrix();
	}
}
