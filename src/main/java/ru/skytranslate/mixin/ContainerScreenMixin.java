package ru.skytranslate.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.MixinTranslate;

/** Заголовок меню и подпись инвентаря: переводим только при отрисовке, сам title не меняем. */
@Mixin(AbstractContainerScreen.class)
public abstract class ContainerScreenMixin {
	@WrapOperation(
			method = "extractLabels",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)V")
	)
	private void skytranslate$translateLabel(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int color, boolean shadow, Operation<Void> original) {
		Component translated = MixinTranslate.translate(text, TranslationKind.MENU_TITLE);
		original.call(g, font, translated, x, y, color, shadow);
	}
}
