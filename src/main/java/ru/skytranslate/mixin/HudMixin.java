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

/** Sidebar, action bar, титры/субтитры. */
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
	private void skytranslate$actionBar(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int color, int backdrop, Operation<Void> original) {
		original.call(g, font, MixinTranslate.translate(text, TranslationKind.ACTION_BAR), x, y, color, backdrop);
	}

	@WrapOperation(
			method = "extractTitle",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;textWithBackdrop(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIII)V")
	)
	private void skytranslate$title(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int color, int backdrop, Operation<Void> original) {
		original.call(g, font, MixinTranslate.translate(text, TranslationKind.TITLE), x, y, color, backdrop);
	}
}
