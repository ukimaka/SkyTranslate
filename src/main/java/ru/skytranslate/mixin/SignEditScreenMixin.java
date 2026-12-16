package ru.skytranslate.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.MixinTranslate;

/** Заголовок/подсказка на экране ввода таблички; вводимый игроком текст не трогаем. */
@Mixin(AbstractSignEditScreen.class)
public abstract class SignEditScreenMixin {
	@WrapOperation(
			method = "extractRenderState",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;centeredText(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V")
	)
	private void skytranslate$signTitle(GuiGraphicsExtractor g, Font font, Component text, int x, int y, int color, Operation<Void> original) {
		original.call(g, font, MixinTranslate.translate(text, TranslationKind.SIGN), x, y, color);
	}
}
