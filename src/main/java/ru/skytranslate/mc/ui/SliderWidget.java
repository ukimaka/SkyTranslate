package ru.skytranslate.mc.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.DoubleFunction;

/** Слайдер с числом; перетаскивание мышью. */
public final class SliderWidget extends AbstractWidget {
	private final DoubleSupplier getter;
	private final DoubleConsumer setter;
	private final double min, max, step;
	private final DoubleFunction<String> format;
	private boolean dragging;

	public SliderWidget(int x, int y, int width, double min, double max, double step,
			DoubleSupplier getter, DoubleConsumer setter, DoubleFunction<String> format) {
		super(x, y, width, 16, Component.empty());
		this.getter = getter;
		this.setter = setter;
		this.min = min;
		this.max = max;
		this.step = step;
		this.format = format;
	}

	private void setFromMouse(double mouseX) {
		double t = (mouseX - getX()) / Math.max(1, width);
		t = Math.max(0, Math.min(1, t));
		double v = min + t * (max - min);
		if (step > 0) v = Math.round(v / step) * step;
		v = Math.max(min, Math.min(max, v));
		setter.accept(v);
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubled) {
		dragging = true;
		setFromMouse(event.x());
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (!dragging || !active || !visible) return false;
		setFromMouse(event.x());
		return true;
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		boolean was = dragging;
		dragging = false;
		return was || super.mouseReleased(event);
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		Font font = Minecraft.getInstance().font;
		int x = getX(), y = getY();
		double v = getter.getAsDouble();
		double t = (v - min) / Math.max(1e-9, max - min);
		t = Math.max(0, Math.min(1, t));
		int trackY = y + 11;
		g.fill(x, trackY, x + width, trackY + 3, 0xFF2A2E38);
		g.fill(x, trackY, x + (int) Math.round(width * t), trackY + 3, Theme.ACCENT_DARK);
		int kx = x + (int) Math.round((width - 3) * t);
		g.fill(kx, trackY - 2, kx + 3, trackY + 5, isHovered() || dragging ? 0xFFFFFFFF : 0xFFD6D9E2);
		String s = format.apply(v);
		g.text(font, s, x, y, Theme.TEXT, false);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
