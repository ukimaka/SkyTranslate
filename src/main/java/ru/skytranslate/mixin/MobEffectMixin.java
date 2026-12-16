package ru.skytranslate.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffect;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.MixinTranslate;

/**
 * Названия эффектов (список эффектов в инвентаре, подсказки): ванильные ru_ru названия берутся
 * без LLM через lookupVanilla (kind UI); неизвестные эффекты переводятся LLM и кэшируются.
 * Амплификатор (II, IX) добавляется после базового имени и остаётся римскими цифрами.
 */
@Mixin(MobEffect.class)
public abstract class MobEffectMixin {
	@ModifyReturnValue(method = "getDisplayName", at = @At("RETURN"))
	private Component skytranslate$effectName(Component original) {
		return MixinTranslate.translate(original, TranslationKind.UI);
	}
}
