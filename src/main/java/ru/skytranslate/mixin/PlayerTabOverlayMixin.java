package ru.skytranslate.mixin;

import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.MixinTranslate;
import ru.skytranslate.mc.SkyblockAddonsCompat;

/** Заголовок и подвал Tab-листа; ники игроков не трогаем. */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin {
	@ModifyVariable(method = "setHeader", at = @At("HEAD"), argsOnly = true)
	private Component skytranslate$header(Component header) {
		return MixinTranslate.translate(header, TranslationKind.TAB);
	}

	@ModifyVariable(method = "setFooter", at = @At("HEAD"), argsOnly = true)
	private Component skytranslate$footer(Component footer) {
		// SBA Compact Tab List сам разбирает английский footer регулярками и строит колонки;
		// переведённый footer ломает разбор третьей колонки. В этом режиме оставляем footer
		// английским, а готовые строки переводит SBA-миксин (TabLine).
		try {
			if (SkyblockAddonsCompat.compactTabListEnabled()) return footer;
		} catch (Throwable ignored) { }
		return MixinTranslate.translate(footer, TranslationKind.TAB);
	}
}
