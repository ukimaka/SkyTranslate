package ru.skytranslate.core.text;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Проверка использования ручных терминов с учётом русских склонений/числа.
 * Термин «Кудра» считается использованным в «с Кудрой», «Магическое везение» — в «к магическому везению».
 * Сравнение идёт по основам слов: LLM не обязана ставить словарь в номинатив, но не должна заменять термин синонимом.
 */
public final class TermValidator {
	private TermValidator() {}

	private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
	private static final String[] ENDINGS = {
			"иями", "ями", "ами", "иях", "иям", "ием", "ией", "ого", "его", "ому", "ему", "ыми", "ими",
			"ью", "ию", "ия", "ие", "ии", "ий", "ия", "ию", "ием", "иях", "иям",
			"ых", "их", "ая", "яя", "ое", "ее", "ые", "ие", "ой", "ей", "ый", "ий", "ом", "ем",
			"ам", "ям", "ах", "ях", "ую", "юю", "ов", "ев", "ей", "а", "я", "о", "е", "ы", "и", "у", "ю", "ь", "й"
	};
	private static final String[] ENDINGS_3 = {"иями", "ями", "ами", "ого", "его", "ому", "ему", "ыми", "ими", "ием", "ией", "иях", "иям", "ью", "ию", "ия", "ие", "ии", "ий", "ых", "их", "ая", "яя", "ое", "ее", "ые", "ой", "ей", "ый", "ом", "ем", "ам", "ям", "ах", "ях", "ую", "юю", "ов", "ев", "а", "я", "о", "е", "ы", "и", "у", "ю", "ь", "й"};

	/** Список терминов, которые не найдены в переводе (в любой допустимой словоформе). */
	public static List<TermHint> missing(String translation, List<TermHint> required) {
		List<TermHint> out = new ArrayList<>();
		if (required == null || required.isEmpty() || translation == null || translation.isBlank()) return out;
		Set<String> seen = new LinkedHashSet<>();
		for (TermHint h : required) {
			if (h == null || h.ru().isBlank() || h.en().isBlank()) continue;
			if (h.ru().equalsIgnoreCase(h.en())) continue;
			if (!seen.add(h.en().toLowerCase(Locale.ROOT))) continue;
			if (!containsInflected(translation, h.ru())) out.add(h);
		}
		return out;
	}

	public static boolean containsInflected(String translation, String ruTerm) {
		if (translation == null || ruTerm == null || ruTerm.isBlank()) return true;
		String tr = normalize(translation);
		List<String> trWords = words(tr);
		String term = normalize(ruTerm);
		if (tr.contains(term)) return true;
		List<String> reqWords = words(term);
		if (reqWords.isEmpty()) return true;
		for (String w : reqWords) {
			if (w.length() <= 1) continue;
			if (hasCyrillic(w)) {
				String st = stem(w);
				if (st.length() < 3) {
					if (!trWords.contains(w)) return false;
				} else {
					boolean ok = false;
					for (String tw : trWords) {
						if (tw.equals(w) || tw.startsWith(st) || (st.length() >= 4 && tw.contains(st))) { ok = true; break; }
					}
					if (!ok) return false;
				}
			} else {
				if (!trWords.contains(w)) return false;
			}
		}
		return true;
	}

	public static String stem(String word) {
		String w = normalize(word);
		if (w.length() <= 4) {
			// Короткие слова: пробуем только самые безопасные окончания, иначе оставляем как есть.
			for (String e : new String[]{"а", "я", "о", "е", "ы", "и", "у", "ю", "ь", "й", "ом", "ем", "ой", "ей"}) {
				if (w.endsWith(e) && w.length() - e.length() >= 3) return w.substring(0, w.length() - e.length());
			}
			return w;
		}
		for (String e : ENDINGS) {
			if (w.endsWith(e) && w.length() - e.length() >= 3) return w.substring(0, w.length() - e.length());
		}
		return w;
	}

	private static boolean hasCyrillic(String s) {
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c >= 'а' && c <= 'я') return true;
		}
		return false;
	}

	private static String normalize(String s) {
		return s.toLowerCase(Locale.ROOT).replace('ё', 'е');
	}

	private static List<String> words(String s) {
		List<String> out = new ArrayList<>();
		Matcher m = WORD.matcher(s);
		while (m.find()) out.add(m.group());
		return out;
	}
}
