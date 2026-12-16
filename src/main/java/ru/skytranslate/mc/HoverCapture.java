package ru.skytranslate.mc;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;

import java.util.ArrayList;
import java.util.List;

/** Последний предмет, для которого рисовался tooltip: используется клавишей H (Deep translate). */
public final class HoverCapture {
	private HoverCapture() {}

	public record Capture(String name, List<String> lore, String itemId, long at, boolean chat) {
		public Capture(String name, List<String> lore, String itemId, long at) {
			this(name, lore, itemId, at, false);
		}
	}

	private static volatile Capture current;

	public static void update(ItemStack stack) {
		try {
			if (stack == null || stack.isEmpty()) return;
			String name = stack.getHoverName().getString();
			List<String> lore = new ArrayList<>();
			ItemLore il = stack.get(DataComponents.LORE);
			if (il != null) {
				for (var c : il.lines()) {
					String s = c.getString();
					if (s != null && !s.isBlank()) lore.add(s);
				}
			}
			current = new Capture(name, List.copyOf(lore), itemId(stack), System.currentTimeMillis(), false);
		} catch (Throwable ignored) { }
	}

	/** Захват строки чата для Alt+H; срок свежести не нужен — экран открывается сразу. */
	public static Capture chatLine(String text) {
		return new Capture(text == null ? "" : text.trim(), List.of(), null, System.currentTimeMillis(), true);
	}

	public static Capture fresh(long maxAgeMs) {
		Capture c = current;
		if (c == null) return null;
		return System.currentTimeMillis() - c.at() <= maxAgeMs ? c : null;
	}

	private static String itemId(ItemStack stack) {
		try {
			CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
			if (cd == null) return null;
			CompoundTag tag = cd.copyTag();
			if (tag.contains("id")) {
				var s = tag.getString("id");
				if (s.isPresent() && !s.get().isBlank()) return s.get();
			}
			if (tag.contains("ExtraAttributes")) {
				var ea = tag.getCompound("ExtraAttributes");
				if (ea.isPresent() && ea.get().contains("id")) {
					var s = ea.get().getString("id");
					if (s.isPresent() && !s.get().isBlank()) return s.get();
				}
			}
		} catch (Throwable ignored) { }
		return null;
	}
}
