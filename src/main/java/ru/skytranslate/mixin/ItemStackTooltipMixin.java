package ru.skytranslate.mixin;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.skytranslate.mc.SkyTranslateClient;
import ru.skytranslate.mc.TooltipTranslator;

import java.util.List;

/**
 * Перевод тултипа ПОСЛЕ Fabric ItemTooltipCallback и других модов.
 *
 * <p>Fabric вызывает ItemTooltipCallback из своего mixin'а (priority 1000) на RETURN метода getTooltipLines.
 * SkyHanni регистрирует свой обработчик лениво (при первом тултипе), то есть позже нашего, и его EnchantParser
 * перекрашивает названия зачарований в золотой. Если переводить раньше, SkyHanni видит уже русский текст,
 * не узнаёт зачарование и золотой цвет теряется. Наш mixin с priority 1500 применяется после Fabric-ового
 * и получает уже итоговый список строк: цвета SkyHanni/других модов сохраняются, а переводим только строки
 * оригинального lore (см. TooltipTranslator).
 */
@Mixin(value = ItemStack.class, priority = 1500)
public abstract class ItemStackTooltipMixin {
	@Inject(method = "getTooltipLines", at = @At(value = "RETURN", ordinal = 1))
	private void skytranslate$translateAfterOtherMods(Item.TooltipContext context, Player player, TooltipFlag flag,
			CallbackInfoReturnable<List<Component>> cir) {
		try {
			SkyTranslateClient c = SkyTranslateClient.instance();
			if (c == null) return;
			List<Component> lines = cir.getReturnValue();
			if (lines == null || lines.isEmpty()) return;
			TooltipTranslator.onTooltip(c, (ItemStack) (Object) this, lines);
		} catch (Throwable ignored) {
			// Никогда не ломаем отрисовку тултипа.
		}
	}
}
