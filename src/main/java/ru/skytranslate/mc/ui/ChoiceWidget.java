package ru.skytranslate.mc.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** Кнопка-переключатель значения (например, режим чата). */
public final class ChoiceWidget extends AbstractWidget {
	private final String[] labels;
	private final String[] values;
	private final Supplier<String> getter;
	private final Consumer<String> setter;

	public ChoiceWidget(int x, int y, int width, String[] labels, String[] values, Supplier<String> getter, Consumer<String> setter) {
		super(x, y, width, 16, Component.empty());
		this.labels = labels;
		this.values = values;
		this.getter = getter;
		this.setter = setter;
	}

	private int current() {
		String v = getter.get();
		for (int i = 0; i < values.length; i++) if (values[i].equalsIgnoreCase(v == null ? "" : v)) return i;
		return 0;
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubled) {
		int next = (current() + 1) % values.length;
		setter.accept(values[next]);
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		Font font = Minecraft.getInstance().font;
		boolean hover = isHovered();
		int x = getX(), y = getY();
		g.fill(x, y, x + width, y + height, hover ? 0xFF2A2F3B : 0xFF20242D);
		g.fill(x, y, x + width, y + 1, hover ? Theme.ACCENT : Theme.BORDER);
		g.fill(x, y + height - 1, x + width, y + height, Theme.BORDER);
		String label = labels[Math.min(current(), labels.length - 1)];
		int tw = font.width(label);
		g.text(font, label, x + (width - tw) / 2, y + 4, hover ? 0xFFFFFFFF : Theme.TEXT, false);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
