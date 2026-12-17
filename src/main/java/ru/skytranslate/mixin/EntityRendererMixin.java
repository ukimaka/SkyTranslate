package ru.skytranslate.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.AltState;
import ru.skytranslate.mc.MixinTranslate;
import ru.skytranslate.mc.SkyTranslateClient;

/**
 * Имена над мобами, NPC и голограммами.
 * <ul>
 *   <li>Настоящие игроки (UUID версии 4) не переводятся — только ники.</li>
 *   <li>Hypixel NPC — это Player-сущности с нестандартным UUID (не версии 4, как в SkyHanni);
 *       их имена переводятся как NPC. Именно они видны сквозь стены, когда голограммы-армор-стенды
 *       за стеной не отрисовываются, поэтому раньше перевод «пропадал».</li>
 *   <li>Армор-стенды (голограммы/подписи NPC) — тоже имена NPC; остальные сущности — имена мобов.</li>
 * </ul>
 */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {
	@ModifyReturnValue(method = "getNameTag", at = @At("RETURN"))
	private Component skytranslate$nameTag(Component original, @Local(argsOnly = true) Entity entity) {
		try {
			if (original == null || entity == null) return original;
			TranslationKind kind;
			if (entity instanceof Player player) {
				// Ник настоящего игрока не трогаем. UUID версии 4 — обычные игроки; у NPC Hypixel UUID другой.
				try {
					if (player.getUUID() != null && player.getUUID().version() == 4) return original;
				} catch (Throwable ignored) {
					return original;
				}
				kind = TranslationKind.NPC_NAME;
			} else if (entity instanceof ArmorStand) {
				kind = TranslationKind.NPC_NAME; // голограммы и подписи NPC
			} else {
				kind = TranslationKind.MOB_NAME;
			}
			SkyTranslateClient c = SkyTranslateClient.instance();
			if (c == null || !c.ready() || !c.active() || c.config() == null) return original;
			if (AltState.down()) return original;
			return MixinTranslate.translate(original, kind);
		} catch (Throwable t) {
			return original;
		}
	}
}
