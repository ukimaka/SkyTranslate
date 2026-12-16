package ru.skytranslate.mc.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;

/** Пункт левого меню категорий. */
public final class SidebarTab extends AbstractWidget {
	private final String label;
	private final BooleanSupplier selected;
	private final Runnable action;

	public SidebarTab(int x, int y, int width, String label, BooleanSupplier selected, Runnable action) {
		super(x, y, width, 21, Component.literal(label));
		this.label = label;
		this.selected = selected;
		this.action = action;
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubled) {
		action.run();
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		Font font = Minecraft.getInstance().font;
		boolean sel = selected.getAsBoolean();
		boolean hover = isHovered();
		int x = getX(), y = getY();
		if (sel) {
			g.fill(x, y, x + width, y + height, 0xFF262B37);
			g.fill(x, y, x + 2, y + height, Theme.ACCENT);
		} else if (hover) {
			g.fill(x, y, x + width, y + height, 0xFF20242D);
		}
		g.text(font, label, x + 12, y + 6, sel ? 0xFFFFFFFF : (hover ? Theme.TEXT : Theme.TEXT_DIM), false);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
