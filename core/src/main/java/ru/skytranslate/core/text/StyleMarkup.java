package ru.skytranslate.core.text;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Стилевая разметка, которую мы передаём в LLM вместе с текстом: ⟦s0⟧…⟦/s0⟧.
 * Модель переводит текст и переносит маркеры на русские фрагменты; мы проверяем,
 * что все маркеры и иконки сохранились, и собираем Component прямо по маркерам.
 */
public final class StyleMarkup {
	private StyleMarkup() {}

	public static final Pattern MARKER = Pattern.compile("⟦(/?)s(\\d+)⟧");

	public static boolean hasMarkup(String s) {
		return s != null && MARKER.matcher(s).find();
	}

	/** Убрать стилевые маркеры, оставив обычный текст. */
	public static String strip(String s) {
		return s == null ? "" : MARKER.matcher(s).replaceAll("");
	}

	/**
	 * Проверить, что перевод сохранил всю разметку исходника: каждая пара ⟦sN⟧…⟦/sN⟧
	 * ровно один раз, без вложенности/пересечений, и что набор иконок внутри каждого
	 * фрагмента и по всему тексту совпадает с оригиналом.
	 */
	public static boolean validate(String source, String translation) {
		if (!hasMarkup(source)) return true;
		if (translation == null || !hasMarkup(translation)) return false;
		Parsed src = parseSpans(source, true);
		if (src == null || src.spans.isEmpty()) return false;
		Parsed tr = parseSpans(translation, false);
		if (tr == null) return false;
		if (!src.spans.keySet().equals(tr.spans.keySet())) return false;
		for (Map.Entry<String, String> e : src.spans.entrySet()) {
			String other = tr.spans.get(e.getKey());
			if (other == null) return false;
			if (!icons(e.getValue()).equals(icons(other))) return false;
		}
		return icons(strip(source)).equals(icons(strip(translation)));
	}

	private record Parsed(Map<String, String> spans) {}

	private static Parsed parseSpans(String text, boolean source) {
		Map<String, String> spans = new LinkedHashMap<>();
		Set<String> opened = new LinkedHashSet<>();
		Set<String> closed = new LinkedHashSet<>();
		Matcher m = MARKER.matcher(text);
		String active = null;
		int contentStart = 0;
		while (m.find()) {
			boolean close = !m.group(1).isEmpty();
			String id = "s" + m.group(2);
			if (!close) {
				if (active != null) return null; // вложенность не поддерживаем
				if (!opened.add(id)) return null; // повтор открытия
				if (closed.contains(id)) return null;
				active = id;
				contentStart = m.end();
			} else {
				if (active == null || !active.equals(id)) return null;
				spans.put(id, text.substring(contentStart, m.start()));
				closed.add(id);
				active = null;
			}
		}
		if (active != null) return null;
		if (!opened.equals(closed)) return null;
		if (source && spans.isEmpty()) return null;
		return new Parsed(spans);
	}

	/** Последовательность иконок/кастомных глифов (PUA, символы, значки) в тексте. */
	private static List<Integer> icons(String s) {
		List<Integer> out = new ArrayList<>();
		if (s == null) return out;
		for (int i = 0; i < s.length(); ) {
			int cp = s.codePointAt(i);
			i += Character.charCount(cp);
			if (isIconCp(cp)) out.add(cp);
		}
		return out;
	}

	private static boolean isIconCp(int cp) {
		if (cp >= 0xE000 && cp <= 0xF8FF) return true;
		if (cp >= 0xF0000 && cp <= 0xFFFFD) return true;
		if (cp == 0x2E15 || cp == 0x2022 || cp == 0x2027 || cp == 0x00B7) return true;
		if (cp <= 0x7F) return false;
		int type = Character.getType(cp);
		return type == Character.OTHER_SYMBOL || type == Character.MATH_SYMBOL || type == Character.MODIFIER_SYMBOL;
	}
}
