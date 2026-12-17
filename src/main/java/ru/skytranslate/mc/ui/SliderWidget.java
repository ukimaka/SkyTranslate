package ru.skytranslate.mc.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import java.util.function.DoubleSupplier;

/**
 * Слайдер в стиле Skyblocker: дорожка с тиками, цветное заполнение, квадратный бегунок.
 * Экран настроек рисует такие слайдеры сам (UiDraw.sliderTrack); класс оставлен для совместимости.
 */
public final class SliderWidget extends AbstractWidget {
	private final DoubleSupplier getter;
	private final DoubleConsumer setter;
	private final double min, max, step;
	private final DoubleFunction<String> format;
	private boolean dragging;

	public SliderWidget(int x, int y, int width, double min, double max, double step,
			DoubleSupplier getter, DoubleConsumer setter, DoubleFunction<String> format) {
		super(x, y, Math.max(40, width), 28, Component.empty());
		this.getter = getter;
		this.setter = setter;
		this.min = min;
		this.max = max;
		this.step = step;
		this.format = format;
	}

	private void setFromMouse(double mouseX) {
		double t = (mouseX - (getX() + 4)) / Math.max(1, getWidth() - 8);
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
		double v = getter.getAsDouble();
		double t = (v - min) / Math.max(1e-9, max - min);
		boolean hover = isHovered() || dragging;
		UiDraw.sliderTrack(g, getX(), getY() + 12, getWidth(), t, hover, dragging);
		String s = format.apply(v);
		g.text(font, s, getX(), getY(), Theme.TEXT, false);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
