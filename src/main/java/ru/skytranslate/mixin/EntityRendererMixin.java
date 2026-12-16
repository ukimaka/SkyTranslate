package ru.skytranslate.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.AltState;
import ru.skytranslate.mc.MixinTranslate;
import ru.skytranslate.mc.SkyTranslateClient;

/** Имена над мобами/NPC; ники игроков не переводим. */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {
	@ModifyReturnValue(method = "getNameTag", at = @At("RETURN"))
	private Component skytranslate$nameTag(Component original, @Local(argsOnly = true) Entity entity) {
		try {
			if (original == null || entity instanceof Player) return original;
			SkyTranslateClient c = SkyTranslateClient.instance();
			if (c == null || !c.ready() || !c.active() || c.config() == null) return original;
			if (c.config().showOriginalOnAlt && AltState.down()) return original;
			return MixinTranslate.translate(original, TranslationKind.MOB_NAME);
		} catch (Throwable t) {
			return original;
		}
	}
}
