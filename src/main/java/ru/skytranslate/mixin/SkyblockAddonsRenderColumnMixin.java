package ru.skytranslate.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.skytranslate.mc.SkyblockAddonsCompat;

import java.util.List;

/**
 * Колонка Tab-листа SkyblockAddons (режим Compact Tab List): отдаём переведённые строки
 * и пересчитанную по ним ширину колонки. SBA разбирает исходный английский подвал сам
 * (см. SkyblockAddonsCompat), поэтому структура колонок Forges / Active Effects / Cookie Buff
 * и форматирование не ломаются; переводятся только готовые строки перед отрисовкой.
 *
 * <p>Хук сделан через возвращаемые значения getLines()/getMaxWidth() и рефлексию по
 * внешним классам SBA — без @Local и без жёсткой зависимости от классов мода.</p>
 */
@Mixin(targets = "com.fix3dll.skyblockaddons.features.tablist.RenderColumn")
public abstract class SkyblockAddonsRenderColumnMixin {
	@Inject(method = "getLines", at = @At("HEAD"), cancellable = true)
	private void skytranslate$getLines(CallbackInfoReturnable<List<?>> cir) {
		try {
			List<?> translated = SkyblockAddonsCompat.translatedLines(this);
			if (translated != null) cir.setReturnValue(translated);
		} catch (Throwable ignored) { }
	}

	@Inject(method = "getMaxWidth", at = @At("HEAD"), cancellable = true)
	private void skytranslate$getMaxWidth(CallbackInfoReturnable<Integer> cir) {
		try {
			Integer w = SkyblockAddonsCompat.translatedMaxWidth(this);
			if (w != null) cir.setReturnValue(w);
		} catch (Throwable ignored) { }
	}
}
