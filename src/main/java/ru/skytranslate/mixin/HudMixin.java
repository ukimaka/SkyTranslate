package ru.skytranslate.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.MixinTranslate;

/** Sidebar, action bar, титры/субтитры и название выбранного предмета над хотбаром. */
@Mixin(Hud.class)
public abstract class HudMixin {
	@WrapOperation(
			method = "displayScoreboardSidebar",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)V")
	)
	private void skytranslate$sidebar(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int color, boolean shadow, Operation<Void> original) {
		original.call(g, font, MixinTranslate.translate(text, TranslationKind.SIDEBAR), x, y, color, shadow);
	}

	@WrapOperation(
			method = "extractOverlayMessage",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;textWithBackdrop(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIII)V")
	)
	private void skytranslate$actionBar(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int width, int color, Operation<Void> original) {
		Component tr = MixinTranslate.translate(text, TranslationKind.ACTION_BAR);
		int w = font.width(tr);
		// textWithBackdrop(font, text, x, y, width, color): центрируем и фон по новой ширине.
		original.call(g, font, tr, x + (width - w) / 2, y, w, color);
	}

	@WrapOperation(
			method = "extractTitle",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;textWithBackdrop(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIII)V")
	)
	private void skytranslate$title(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int width, int color, Operation<Void> original) {
		Component tr = MixinTranslate.translate(text, TranslationKind.TITLE);
		int w = font.width(tr);
		original.call(g, font, tr, x + (width - w) / 2, y, w, color);
	}

	/**
	 * Название выбранного предмета над хотбаром: ванильный {@code Hud.extractSelectedItemName}
	 * собирает Component из {@code lastToolHighlight.getHoverName()} и рисует через textWithBackdrop.
	 * Переводим как ITEM_NAME (группа «Названия предметов», база/кэш/LLM), цвет редкости/курсив/альфа
	 * сохраняются; x и ширину фона пересчитываем под русскую строку.
	 */
	@WrapOperation(
			method = "extractSelectedItemName",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;textWithBackdrop(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIII)V")
	)
	private void skytranslate$selectedItemName(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int width, int color, Operation<Void> original) {
		Component tr = MixinTranslate.translate(text, TranslationKind.ITEM_NAME);
		int w = font.width(tr);
		original.call(g, font, tr, x + (width - w) / 2, y, w, color);
	}
}
