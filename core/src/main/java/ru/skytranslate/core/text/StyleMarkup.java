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
 * Иконки внутри текста заменены плейсхолдерами ⟦i0⟧, ⟦i1⟧… и хранятся в карте у mc-слоя.
 * Модель переводит текст и переносит маркеры на русские фрагменты; мы проверяем,
 * что все маркеры и иконки сохранились, при необходимости возвращаем потерянные иконки
 * в нужный фрагмент и собираем Component прямо по маркерам.
 */
public final class StyleMarkup {
	private StyleMarkup() {}

	public static final Pattern MARKER = Pattern.compile("⟦(/?)s(\\d+)⟧");
	public static final Pattern ICON = Pattern.compile("⟦i(\\d+)⟧");
	private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
	private static final Pattern NON_SPACE = Pattern.compile("\\S+");

	public static boolean hasMarkup(String s) {
		return s != null && MARKER.matcher(s).find();
	}

	public static boolean hasMarkupSource(String s) {
		return s != null && (MARKER.matcher(s).find() || ICON.matcher(s).find());
	}

	/** Убрать стилевые маркеры, оставив обычный текст. */
	public static String strip(String s) {
		return s == null ? "" : MARKER.matcher(s).replaceAll("");
	}

	/** Убрать и стилевые маркеры, и плейсхолдеры иконок (для обычного текста). */
	public static String stripAll(String s) {
		if (s == null) return "";
		return ICON.matcher(MARKER.matcher(s).replaceAll("")).replaceAll("");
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
			if (!iconTokens(e.getValue()).equals(iconTokens(other))) return false;
		}
		return iconTokens(strip(source)).equals(iconTokens(strip(translation)));
	}

	/**
	 * Если модель сохранила все маркеры, но потеряла/продублировала иконки внутри фрагментов —
	 * вернуть иконки из оригинала в те же фрагменты по относительной позиции среди слов.
	 * Возвращает исправленную разметку или null, если сама структура маркеров сломана.
	 */
	public static String repairIcons(String source, String translation) {
		if (!hasMarkup(source) || translation == null || !hasMarkup(translation)) return null;
		Parsed src = parseSpans(source, true);
		Parsed tr = parseSpans(translation, false);
		if (src == null || tr == null || !src.spans.keySet().equals(tr.spans.keySet())) return null;
		Matcher m = MARKER.matcher(translation);
		StringBuilder out = new StringBuilder(translation.length() + 16);
		int last = 0;
		String active = null;
		int contentStart = 0;
		while (m.find()) {
			boolean close = !m.group(1).isEmpty();
			String id = "s" + m.group(2);
			if (!close) {
				if (active != null) return null;
				out.append(stripIcons(translation.substring(last, m.start())));
				out.append(translation, m.start(), m.end());
				active = id;
				contentStart = m.end();
				last = m.end();
			} else {
				if (active == null || !active.equals(id)) return null;
				String content = translation.substring(contentStart, m.start());
				out.append(repairSpan(src.spans.get(id), content));
				out.append(translation, m.start(), m.end());
				active = null;
				last = m.end();
			}
		}
		if (active != null) return null;
		out.append(stripIcons(translation.substring(last)));
		return out.toString();
	}

	private static String repairSpan(String srcContent, String transContent) {
		List<String> need = iconTokens(srcContent);
		List<String> have = iconTokens(transContent);
		if (need.equals(have)) return transContent;
		if (need.isEmpty()) return stripIcons(transContent);
		String plain = stripIcons(transContent);
		String srcPlain = stripIcons(srcContent);
		List<int[]> trWords = wordSpans(plain);
		int totalWords = countWords(srcPlain);
		// позиции вставки в plain (с учётом уже вставленных будем собирать с конца)
		Matcher im = ICON.matcher(srcContent);
		List<int[]> ins = new ArrayList<>(); // {pos, indexInNeed, wsBefore, wsAfter}
		int k = 0;
		while (im.find()) {
			int idx = im.start(), end = im.end();
			if (k >= need.size()) break;
			int wordsBefore = countWords(stripIcons(srcContent.substring(0, idx)));
			boolean wsBefore = idx > 0 && Character.isWhitespace(srcContent.charAt(idx - 1));
			boolean wsAfter = end < srcContent.length() && Character.isWhitespace(srcContent.charAt(end));
			int pos;
			if (totalWords == 0 || trWords.isEmpty()) {
				pos = totalWords == 0 ? 0 : plain.length();
			} else {
				int target = (int) Math.round(wordsBefore * (double) trWords.size() / totalWords);
				if (target <= 0) pos = trWords.get(0)[0];
				else if (target >= trWords.size()) pos = trWords.get(trWords.size() - 1)[1];
				else pos = wsBefore ? trWords.get(target)[0] : trWords.get(target - 1)[1];
			}
			ins.add(new int[]{pos, k, wsBefore ? 1 : 0, wsAfter ? 1 : 0});
			k++;
		}
		// несколько вставок с одинаковой позицией: вставляем с конца, чтобы сохранить порядок
		StringBuilder cur = new StringBuilder(plain);
		for (int q = ins.size() - 1; q >= 0; q--) {
			int[] x = ins.get(q);
			int pos = Math.max(0, Math.min(cur.length(), x[0]));
			boolean spBefore = x[2] != 0 && pos > 0 && !Character.isWhitespace(cur.charAt(pos - 1));
			boolean spAfter = x[3] != 0 && pos < cur.length() && !Character.isWhitespace(cur.charAt(pos));
			StringBuilder insStr = new StringBuilder();
			if (spBefore) insStr.append(' ');
			insStr.append(need.get(x[1]));
			if (spAfter) insStr.append(' ');
			cur.insert(pos, insStr);
		}
		return cur.toString();
	}

	private static List<int[]> wordSpans(String text) {
		List<int[]> out = new ArrayList<>();
		Matcher m = NON_SPACE.matcher(text);
		while (m.find()) out.add(new int[]{m.start(), m.end()});
		return out;
	}

	private static int countWords(String text) {
		Matcher m = WORD.matcher(text);
		int n = 0;
		while (m.find()) n++;
		return n;
	}

	private static String stripIcons(String s) {
		return s == null ? "" : ICON.matcher(s).replaceAll("");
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

	/** Последовательность иконок: плейсхолдеры ⟦iN⟧ (и на всякий случай сырые PUA/символы). */
	private static List<String> iconTokens(String s) {
		List<String> out = new ArrayList<>();
		if (s == null) return out;
		Matcher im = ICON.matcher(s);
		int i = 0;
		while (i < s.length()) {
			int cp = s.codePointAt(i);
			if (cp == '⟦') {
				im.region(i, s.length());
				if (im.lookingAt()) { out.add(im.group()); i = im.end(); continue; }
			}
			if (isIconCp(cp)) out.add("c:" + cp);
			i += Character.charCount(cp);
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
