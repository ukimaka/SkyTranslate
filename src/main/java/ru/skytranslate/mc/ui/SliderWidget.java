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

	private static final int KNOB_PAD = 6;

	private void setFromMouse(double mouseX) {
		double t = (mouseX - (getX() + KNOB_PAD)) / Math.max(1, width - 2 * KNOB_PAD);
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
		boolean hover = isHovered() || dragging;
		int trackX = x + 2, trackRight = x + width - 2;
		int trackY = y + 10;
		// Дорожка-пилюля (закруглённые края) вместо квадратной полосы.
		pill(g, trackX, trackY, trackRight, 5, 0xFF2A2E38);
		int cx = x + KNOB_PAD + (int) Math.round((width - 2 * KNOB_PAD) * t);
		int fillRight = Math.max(trackX + 5, Math.min(trackRight, cx + 1));
		pill(g, trackX, trackY, fillRight, 5, hover ? Theme.ACCENT : Theme.ACCENT_DARK);
		// Круглый бегунок 7×7 (без квадратных полос на краях).
		drawKnob(g, cx, trackY + 2, hover);
		String s = format.apply(v);
		g.text(font, s, x, y, Theme.TEXT, false);
	}

	/** Пилюля высотой 4–6 px: скруглённые верх/низ, без острых углов. */
	private static void pill(GuiGraphicsExtractor g, int x0, int y, int x1, int h, int color) {
		if (x1 <= x0) return;
		if (x1 - x0 < 4) { g.fill(x0, y + 1, x1, y + h - 1, color); return; }
		g.fill(x0 + 2, y, x1 - 2, y + 1, color);
		g.fill(x0 + 1, y + 1, x1 - 1, y + h - 1, color);
		g.fill(x0 + 2, y + h - 1, x1 - 2, y + h, color);
	}

	private static void fillRow(GuiGraphicsExtractor g, int cx, int y, int len, int color) {
		int x0 = cx - len / 2;
		g.fill(x0, y, x0 + len, y + 1, color);
	}

	private static void drawKnob(GuiGraphicsExtractor g, int cx, int cy, boolean hover) {
		int ring = hover ? Theme.ACCENT : 0xFF23262E;
		// Внешний круг 7×7.
		fillRow(g, cx, cy - 3, 3, ring);
		fillRow(g, cx, cy - 2, 5, ring);
		fillRow(g, cx, cy - 1, 7, ring);
		fillRow(g, cx, cy, 7, ring);
		fillRow(g, cx, cy + 1, 7, ring);
		fillRow(g, cx, cy + 2, 5, ring);
		fillRow(g, cx, cy + 3, 3, ring);
		// Светлая середина 5×5.
		int inner = hover ? 0xFFFFFFFF : 0xFFE8EAF0;
		fillRow(g, cx, cy - 2, 3, inner);
		fillRow(g, cx, cy - 1, 5, inner);
		fillRow(g, cx, cy, 5, inner);
		fillRow(g, cx, cy + 1, 5, inner);
		fillRow(g, cx, cy + 2, 3, inner);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
