package ru.skytranslate.mixin;

import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.MixinTranslate;

/** Заголовок и подвал Tab-листа; ники игроков не трогаем. */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin {
	@ModifyVariable(method = "setHeader", at = @At("HEAD"), argsOnly = true)
	private Component skytranslate$header(Component header) {
		return MixinTranslate.translate(header, TranslationKind.TAB);
	}

	@ModifyVariable(method = "setFooter", at = @At("HEAD"), argsOnly = true)
	private Component skytranslate$footer(Component footer) {
		return MixinTranslate.translate(footer, TranslationKind.TAB);
	}
}
