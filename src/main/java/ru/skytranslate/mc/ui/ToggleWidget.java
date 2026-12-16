package ru.skytranslate.mc.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Тумблер в стиле Skyblocker: зелёный — включено. */
public final class ToggleWidget extends AbstractWidget {
	private final BooleanSupplier getter;
	private final Consumer<Boolean> setter;

	public ToggleWidget(int x, int y, BooleanSupplier getter, Consumer<Boolean> setter) {
		super(x, y, 34, 16, Component.empty());
		this.getter = getter;
		this.setter = setter;
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubled) {
		setter.accept(!getter.getAsBoolean());
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		boolean on = getter.getAsBoolean();
		int x = getX(), y = getY();
		int track = on ? Theme.GREEN : 0xFF40454F;
		int trackEdge = on ? Theme.GREEN_DARK : 0xFF2C3038;
		// Пилюля из прямоугольников (без шейдеров).
		g.fill(x + 1, y + 5, x + width - 1, y + height - 5, track);
		g.fill(x + 3, y + 3, x + width - 3, y + height - 3, track);
		g.fill(x + 5, y + 1, x + width - 5, y + height - 1, track);
		g.fill(x + 1, y, x + width - 1, y + 1, trackEdge);
		g.fill(x + 1, y + height - 1, x + width - 1, y + height, trackEdge);
		int kx = on ? x + width - 14 : x + 2;
		int ky = y + 2;
		g.fill(kx + 1, ky, kx + 11, ky + 12, 0xFFE9ECF2);
		g.fill(kx, ky + 1, kx + 12, ky + 11, 0xFFE9ECF2);
		g.fill(kx + 2, ky + 2, kx + 10, ky + 10, 0xFFFFFFFF);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
