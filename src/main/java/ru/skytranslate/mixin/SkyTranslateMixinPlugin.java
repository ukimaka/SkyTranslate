package ru.skytranslate.mixin;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Необязательные совместимости: миксины Custom Scoreboard и SkyblockAddons подключаются
 * только если соответствующий мод действительно установлен, иначе игра без него не должна падать.
 */
public final class SkyTranslateMixinPlugin implements IMixinConfigPlugin {
	@Override
	public void onLoad(String mixinPackage) { }

	@Override
	public String getRefMapperConfig() { return null; }

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		if (mixinClassName == null) return true;
		try {
			if (mixinClassName.endsWith("CustomScoreboardMixin")) {
				return FabricLoader.getInstance().isModLoaded("customscoreboard");
			}
			if (mixinClassName.contains("SkyblockAddons")) {
				return FabricLoader.getInstance().isModLoaded("skyblockaddons");
			}
		} catch (Throwable ignored) {
			return false;
		}
		return true;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }

	@Override
	public List<String> getMixins() { return null; }

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) { }

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) { }
}
