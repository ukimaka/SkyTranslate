package ru.skytranslate.mc.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Небольшая кнопка действия в стиле Skyblocker. */
public final class ActionButton extends AbstractWidget {
	private final String label;
	private final Runnable action;
	private final int fill;
	private final int textColor;

	public ActionButton(int x, int y, int width, String label, Runnable action) {
		this(x, y, width, 16, label, action, 0xFF252A34, Theme.TEXT);
	}

	public ActionButton(int x, int y, int width, int height, String label, Runnable action) {
		this(x, y, width, height, label, action, 0xFF252A34, Theme.TEXT);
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
		g.fill(x, y, x + width, y + height, hover ? 0xFF343A48 : fill);
		g.fill(x, y, x + width, y + 1, hover ? Theme.ACCENT : Theme.BORDER);
		g.fill(x, y + height - 1, x + width, y + height, Theme.BORDER);
		String l = label;
		int tw = font.width(l);
		if (tw > width - 8) {
			while (l.length() > 4 && font.width(l + "…") > width - 8) l = l.substring(0, l.length() - 1);
			l = l + "…";
			tw = font.width(l);
		}
		g.text(font, l, x + (width - tw) / 2, y + (height - 8) / 2, active ? (hover ? 0xFFFFFFFF : textColor) : Theme.TEXT_MUTED, false);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
