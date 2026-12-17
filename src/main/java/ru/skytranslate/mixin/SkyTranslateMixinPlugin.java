package ru.skytranslate.mixin;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Необязательные совместимости: миксин CustomScoreboard подключается только если мод
 * Custom Scoreboard действительно установлен, иначе игра без него не должна падать.
 */
public final class SkyTranslateMixinPlugin implements IMixinConfigPlugin {
	@Override
	public void onLoad(String mixinPackage) { }

	@Override
	public String getRefMapperConfig() { return null; }

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		if (mixinClassName != null && mixinClassName.endsWith("CustomScoreboardMixin")) {
			try {
				return FabricLoader.getInstance().isModLoaded("customscoreboard");
			} catch (Throwable ignored) {
				return false;
			}
		}
		if (mixinClassName != null && mixinClassName.contains("SkyblockAddons")) {
			try {
				return FabricLoader.getInstance().isModLoaded("skyblockaddons");
			} catch (Throwable ignored) {
				return false;
			}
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
