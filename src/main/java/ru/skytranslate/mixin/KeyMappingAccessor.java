package ru.skytranslate.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Доступ к текущей (в т.ч. переназначенной) клавише KeyMapping для обработчиков в экранах. */
@Mixin(KeyMapping.class)
public interface KeyMappingAccessor {
	@Accessor("key")
	InputConstants.Key skytranslate$getKey();

	@Accessor("key")
	void skytranslate$setKey(InputConstants.Key key);
}
