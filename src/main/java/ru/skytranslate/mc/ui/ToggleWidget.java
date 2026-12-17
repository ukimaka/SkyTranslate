package ru.skytranslate.mc.ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Тумблер в стиле Skyblocker (дорожка с тиками, красный/зелёный квадратный бегунок).
 * Экран настроек рисует такие тумблеры сам (UiDraw.toggle); класс оставлен для совместимости.
 */
public final class ToggleWidget extends AbstractWidget {
	private final BooleanSupplier getter;
	private final Consumer<Boolean> setter;

	public ToggleWidget(int x, int y, BooleanSupplier getter, Consumer<Boolean> setter) {
		super(x, y, UiDraw.TOGGLE_W, UiDraw.TOGGLE_H, Component.empty());
		this.getter = getter;
		this.setter = setter;
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubled) {
		setter.accept(!getter.getAsBoolean());
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		UiDraw.toggle(g, getX(), getY(), getter.getAsBoolean(), isHovered());
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
