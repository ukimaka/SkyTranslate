package ru.skytranslate.core.text;

import ru.skytranslate.core.data.BaseData;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Предперевод известных ручных терминов внутри английских строк перед отправкой в нейросеть.
 *
 * <p>Идея: не заставлять модель заново переводить то, что уже есть в базе. В строке
 * «Gain +45☯ Combat Wisdom against Endermen.» термин «Combat Wisdom» заменяется на
 * «Обучаемость бою», и модель видит уже русский фрагмент. Промпт требует не переводить
 * русские фрагменты повторно, а только переводить оставшийся английский текст и согласовывать
 * с ними перевод. Это экономит токены и стабилизирует терминологию.</p>
 *
 * <p>Безопасность: заменяются только термины без цифр, иконок и §; маскирование чисел и
 * KEEP-терминов остаётся тем же (проверяется в TranslationService), поэтому кэш и плейсхолдеры
 * не ломаются. Если строка уже полностью русская, она не меняется.</p>
 */
public final class TermPretranslator {
	private TermPretranslator() {}

	/** Уже переведённые русские слова и плейсхолдеры не трогаем. */
	private static boolean isCyrillic(char c) {
		return c >= 'А' && c <= 'я' || c == 'Ё' || c == 'ё';
	}

	/**
	 * Заменить известные ручные термины на русские в исходной строке.
	 * Возвращает исходную строку, если замен нет.
	 */
	public static String apply(BaseData base, String source) {
		if (base == null || source == null || source.isBlank()) return source;
		List<Map.Entry<String, String>> terms = base.pretranslateTerms;
		if (terms == null || terms.isEmpty()) return source;
		String lower = source.toLowerCase(Locale.ROOT);
		boolean[] covered = new boolean[source.length()];
		List<int[]> matches = new ArrayList<>(); // {start, end, termIndex}
		// Термины уже отсортированы по длине убыв. в BaseData; на всякий случай сортируем копию индексов.
		Integer[] order = new Integer[terms.size()];
		for (int i = 0; i < order.length; i++) order[i] = i;
		java.util.Arrays.sort(order, Comparator.comparingInt((Integer i) -> terms.get(i).getKey().length()).reversed());
		for (int ti : order) {
			Map.Entry<String, String> e = terms.get(ti);
			String en = e.getKey();
			String ru = e.getValue();
			if (en == null || en.isEmpty() || ru == null || ru.isBlank()) continue;
			if (en.length() > source.length()) continue;
			int from = 0;
			while (true) {
				int idx = lower.indexOf(en, from);
				if (idx < 0) break;
				from = idx + 1;
				int end = idx + en.length();
				if (idx > 0 && Character.isLetterOrDigit(source.charAt(idx - 1))) continue;
				if (end < source.length() && Character.isLetterOrDigit(source.charAt(end))) continue;
				boolean overlap = false;
				for (int i = idx; i < end; i++) if (covered[i]) { overlap = true; break; }
				if (overlap) continue;
				// Не заменяем термин, если он уже часть русского слова/фрагмента.
				if (idx > 0 && isCyrillic(source.charAt(idx - 1))) continue;
				for (int i = idx; i < end; i++) covered[i] = true;
				matches.add(new int[]{idx, end, ti});
				break; // одного вхождения термина в строке достаточно
			}
		}
		if (matches.isEmpty()) return source;
		matches.sort(Comparator.comparingInt(a -> a[0]));
		StringBuilder out = new StringBuilder(source.length() + 32);
		int pos = 0;
		for (int[] m : matches) {
			if (m[0] < pos) continue;
			out.append(source, pos, m[0]);
			String ru = terms.get(m[2]).getValue();
			String en = terms.get(m[2]).getKey();
			char firstEn = source.charAt(m[0]);
			if (base.isStatTerm(en)) {
				// Составное название способности вроде «Mining Speed Boost» не разрезаем на
				// «скорости добычи Boost»: оставляем английским целиком, чтобы модель перевела
				// его как «Ускорение скорости добычи» (пример есть в промпте), а падеж затем
				// проверит пост-коррекция.
				if (RussianDeclension.followedByCompoundHead(source, m[1])) {
					out.append(source, m[0], m[1]);
					pos = m[1];
					continue;
				}
				// Характеристики склоняем по английскому контексту: «+45☯ Combat Wisdom» →
				// «+45☯ обучаемости бою», «Increases Mining Speed» → «скорость добычи»,
				// «Mining Speed: +250» → именительный.
				RussianDeclension.Case c = RussianDeclension.caseFor(source, m[0], m[1]);
				ru = RussianDeclension.form(ru, c);
				if (isSentenceStart(source, m[0])) {
					if (Character.isUpperCase(firstEn)) ru = RussianDeclension.upperFirst(ru);
				} else {
					ru = RussianDeclension.lowerFirst(ru);
				}
			} else if (Character.isLowerCase(firstEn) && ru.length() > 1 && Character.isUpperCase(ru.charAt(0))) {
				// «damage» в середине предложения → «урон», а не «Урон».
				ru = Character.toLowerCase(ru.charAt(0)) + ru.substring(1);
			}
			out.append(ru);
			pos = m[1];
		}
		out.append(source, pos, source.length());
		return out.toString();
	}

	private static boolean isSentenceStart(String s, int idx) {
		int i = idx - 1;
		while (i >= 0 && Character.isWhitespace(s.charAt(i))) i--;
		if (i < 0) return true;
		char c = s.charAt(i);
		return c == '.' || c == '!' || c == '?';
	}
}
