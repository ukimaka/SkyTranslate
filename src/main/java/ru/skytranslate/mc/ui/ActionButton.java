package ru.skytranslate.mc.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Кнопка действия в тёмном стиле Skyblocker: прямоугольник с тонкой рамкой и лёгким бликом.
 * Используется редакторами кэша/глоссария, диалогом подтверждения и экраном глубокого перевода.
 */
public final class ActionButton extends AbstractWidget {
	private final String label;
	private final Runnable action;
	private final int fill;
	private final int textColor;

	public ActionButton(int x, int y, int width, String label, Runnable action) {
		this(x, y, width, 16, label, action, Theme.BUTTON_BG, Theme.TEXT);
	}

	public ActionButton(int x, int y, int width, int height, String label, Runnable action) {
		this(x, y, width, height, label, action, Theme.BUTTON_BG, Theme.TEXT);
	}

	public ActionButton(int x, int y, int width, int height, String label, Runnable action, int fill, int textColor) {
		super(x, y, width, height, Component.literal(label));
		this.label = label;
		this.action = action;
		this.fill = fill;
		this.textColor = textColor;
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubled) {
		action.run();
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		Font font = Minecraft.getInstance().font;
		boolean hover = isHovered() && active;
		int x = getX(), y = getY();
		int bg = hover ? UiDraw.mix(fill, 0xFFFFFFFF, 0.14f) : fill;
		int border = UiDraw.mix(fill, 0xFFFFFFFF, hover ? 0.44f : 0.24f);
		g.fill(x, y, x + width, y + height, bg);
		g.fill(x, y, x + width, y + 1, border);
		g.fill(x, y + height - 1, x + width, y + height, border);
		g.fill(x, y, x + 1, y + height, border);
		g.fill(x + width - 1, y, x + width, y + height, border);
		g.fill(x + 1, y + 1, x + width - 1, y + 2, UiDraw.mix(bg, 0xFFFFFFFF, 0.10f));
		String l = UiDraw.trim(font, label, width - 8);
		int tw = font.width(l);
		g.text(font, l, x + (width - tw) / 2, y + (height - 8) / 2, active ? textColor : Theme.TEXT_MUTED, false);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
