package ru.skytranslate.mc;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.PlainTextContents;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Перенос перевода на Component с сохранением стилей/шрифтов/click-событий.
 * Цветовые сегменты распределяются пропорционально длине; для одно-стилевых строк стиль точен.
 */
public final class ComponentTranslator {
	private ComponentTranslator() {}

	public record Run(String text, Style style) {}

	public static String plain(Component c) {
		return c == null ? "" : c.getString();
	}

	/** Собрать стилевые сегменты с учётом наследования стилей. */
	public static List<Run> flatten(Component c) {
		List<Run> runs = new ArrayList<>();
		if (c == null) return runs;
		try {
			c.visit((style, text) -> {
				if (text != null && !text.isEmpty()) runs.add(new Run(text, style == null ? Style.EMPTY : style));
				return Optional.empty();
			}, Style.EMPTY);
		} catch (Throwable t) {
			// Непредвиденный компонент: один плоский сегмент.
			runs.clear();
			runs.add(new Run(c.getString(), c.getStyle() == null ? Style.EMPTY : c.getStyle()));
		}
		if (runs.isEmpty() && !plain(c).isEmpty()) runs.add(new Run(plain(c), c.getStyle() == null ? Style.EMPTY : c.getStyle()));
		return runs;
	}

	private static Style sanitize(Style s, boolean stripHover, Component hoverOriginal) {
		Style out = s == null ? Style.EMPTY : s;
		if (stripHover) out = out.withHoverEvent(null);
		if (hoverOriginal != null) out = out.withHoverEvent(new HoverEvent.ShowText(hoverOriginal));
		return out;
	}

	/**
	 * Пересобрать компонент с переводом.
	 * @param stripHover убрать исходные hover-события (для чата: оригинал показываем только по Alt)
	 * @param hoverOriginal если не null — навесить hover с оригиналом (Alt зажат)
	 */
	public static Component rebuild(Component original, String translated, boolean stripHover, Component hoverOriginal) {
		if (original == null) return Component.literal(translated == null ? "" : translated);
		if (translated == null || translated.isEmpty()) return original;
		List<Run> runs = flatten(original);
		if (runs.isEmpty()) return Component.literal(translated);
		if (runs.size() == 1 || allSameStyle(runs)) {
			Style st = sanitize(runs.get(0).style(), stripHover, hoverOriginal);
			if (runs.size() > 1) {
				// одинаковый стиль у всех — берём самый «полный» (click/hover первого)
				for (Run r : runs) if (r.style().getClickEvent() != null) { st = sanitize(r.style(), stripHover, hoverOriginal); break; }
			}
			return Component.literal(translated).withStyle(st);
		}
		int origTotal = 0;
		for (Run r : runs) origTotal += r.text().length();
		if (origTotal <= 0) return Component.literal(translated).withStyle(sanitize(runs.get(0).style(), stripHover, hoverOriginal));
		MutableComponent out = Component.empty();
		int transLen = translated.length();
		int pos = 0;
		int acc = 0;
		for (Run r : runs) {
			acc += r.text().length();
			int end = (int) Math.round((double) transLen * acc / origTotal);
			if (end < pos) end = pos;
			if (end > transLen) end = transLen;
			if (end > pos) {
				String sub = translated.substring(pos, end);
				if (!sub.isEmpty()) out.append(Component.literal(sub).withStyle(sanitize(r.style(), stripHover, hoverOriginal)));
				pos = end;
			}
		}
		if (pos < transLen) {
			Run last = runs.get(runs.size() - 1);
			out.append(Component.literal(translated.substring(pos)).withStyle(sanitize(last.style(), stripHover, hoverOriginal)));
		}
		return out;
	}

	private static boolean allSameStyle(List<Run> runs) {
		Style first = runs.get(0).style();
		for (int i = 1; i < runs.size(); i++) {
			if (!first.equals(runs.get(i).style())) return false;
		}
		return true;
	}

	/** Оставить оригинальный текст и стили, навесив hover с переведённым текстом (режим чата HOVER). */
	public static Component withHover(Component original, Component hover) {
		if (original == null) return hover == null ? Component.empty() : hover;
		if (hover == null) return original;
		List<Run> runs = flatten(original);
		if (runs.isEmpty()) return Component.literal(plain(original)).withStyle(Style.EMPTY.withHoverEvent(new HoverEvent.ShowText(hover)));
		MutableComponent out = Component.empty();
		for (Run r : runs) {
			out.append(Component.literal(r.text()).withStyle(sanitize(r.style(), true, hover)));
		}
		return out;
	}

	/** Простой литерал с цветом (для служебных строк). */
	public static MutableComponent literal(String text, int color) {
		return Component.literal(text).withStyle(Style.EMPTY.withColor(color));
	}
}
