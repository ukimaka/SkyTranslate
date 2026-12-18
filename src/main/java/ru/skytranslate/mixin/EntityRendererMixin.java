package ru.skytranslate.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.AltState;
import ru.skytranslate.mc.EntityNameTags;
import ru.skytranslate.mc.MixinTranslate;
import ru.skytranslate.mc.SkyTranslateClient;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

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
	/** Соответствие render-state → сущность: нужно для страховочного перевода перед отрисовкой. */
	private static final Map<EntityRenderState, Entity> STATE_ENTITIES = Collections.synchronizedMap(new WeakHashMap<>());

	@ModifyReturnValue(method = "getNameTag", at = @At("RETURN"))
	private Component skytranslate$nameTag(Component original, @Local(argsOnly = true) Entity entity) {
		try {
			if (original == null || entity == null) return original;
			// Ник настоящего игрока не трогаем. UUID версии 4 — обычные игроки; у NPC Hypixel UUID другой.
			TranslationKind kind = EntityNameTags.kindFor(entity);
			if (kind == null) return original;
			SkyTranslateClient c = SkyTranslateClient.instance();
			if (c == null || !c.ready() || !c.active() || c.config() == null) return original;
			if (AltState.down()) return original;
			return MixinTranslate.translate(original, kind);
		} catch (Throwable t) {
			return original;
		}
	}

	@Inject(method = "extractRenderState", at = @At("RETURN"))
	private void skytranslate$rememberEntity(Entity entity, EntityRenderState state, float partialTick, CallbackInfo ci) {
		try {
			if (entity != null && state != null) STATE_ENTITIES.put(state, entity);
		} catch (Throwable ignored) { }
	}

	/**
	 * Финальный страховочный перевод перед отрисовкой имени: другие моды (Skyblocker/SkyHanni/
	 * SkyOcean/Catharsis и т.п.) тоже меняют getNameTag или аргумент submitNameTag, из-за чего
	 * перевод мог теряться. Здесь имя уже прошло все их изменения; если оно всё ещё английское —
	 * переводим. Ники реальных игроков и уже русские строки пропускаются.
	 */
	@Inject(method = "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V", at = @At("HEAD"))
	private void skytranslate$finalName(EntityRenderState state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera, int yOffset, CallbackInfo ci) {
		try {
			if (state == null) return;
			Entity entity = STATE_ENTITIES.get(state);
			if (entity != null) EntityNameTags.translateState(entity, state);
		} catch (Throwable ignored) { }
	}
}
