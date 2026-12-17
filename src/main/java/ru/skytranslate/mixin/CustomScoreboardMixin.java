package ru.skytranslate.mixin;

import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.service.TranslationService;
import ru.skytranslate.mc.AltState;
import ru.skytranslate.mc.ComponentTranslator;
import ru.skytranslate.mc.SkyTranslateClient;

/**
 * Совместимость с модом Custom Scoreboard: он сам собирает строки scoreboard из Component и
 * рисует их через Olympus TextWidget, поэтому ванильный хук HudMixin его не видит.
 * Переводим строку на этапе создания TextWidget (asTextWidget(Component)); строки
 * пересобираются модом несколько раз в секунду, поэтому «ожидающий» перевод применится
 * при следующей пересборке. Группа «Переводить меню других модов» выключает совместимость.
 */
@Mixin(targets = "me.owdding.customscoreboard.core.ScoreboardLineKt")
public abstract class CustomScoreboardMixin {
	@ModifyVariable(
			method = "asTextWidget(Lnet/minecraft/network/chat/Component;)Learth/terrarium/olympus/client/components/string/TextWidget;",
			at = @At("HEAD"),
			argsOnly = true
	)
	private static Component skytranslate$asTextWidget(Component text) {
		try {
			if (text == null) return null;
			SkyTranslateClient c = SkyTranslateClient.instance();
			if (c == null || !c.ready() || !c.active() || c.config() == null || !c.config().enabled) return text;
			var cfg = c.config();
			if (cfg.groups == null || !cfg.groups.otherModsMenus) return text;
			if (AltState.down()) return text;
			String plain = text.getString();
			if (plain == null || plain.isBlank()) return text;
			TranslationKind kind = TranslationKind.SIDEBAR;
			try {
				if (c.service().base() != null && c.service().base().isLocationLine(plain)) kind = TranslationKind.LOCATION;
			} catch (Throwable ignored) { }
			TranslationService.Result r = c.service().translate(kind, plain);
			if (r == null || r.pending() || !r.translated() || r.text() == null || r.text().isBlank()) return text;
			if (r.text().equals(plain)) return text;
			return ComponentTranslator.rebuild(text, r.text(), false, null);
		} catch (Throwable t) {
			return text;
		}
	}
}
