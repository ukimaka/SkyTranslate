package ru.skytranslate.core.text;

import ru.skytranslate.core.data.BaseData;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Маскирование перед отправкой в LLM:
 *  - большие числа, проценты и числа с суффиксами -> ⟦n0⟧; малые целые 1..99 без суффиксов остаются цифрами (для согласования «1 монета / 2 монеты / 21 монета»);
 *  - KEEP-термины -> ⟦k0⟧ (вернуть как в оригинале).
 * Ручные TRANSLATE-термины НЕ заменяются плейсхолдерами: LLM видит их в контексте и склоняет,
 * а обязательность нужной основы проверяет TermValidator. Это исправляет «с Кудра» → «с Кудрой»
 * и «к Магическое везение» → «к Магическому везению».
 */
public final class TextMasker {
	private TextMasker() {}

	private record Term(String enLower, String value, boolean keep) {}

	public static MaskedText mask(String raw, BaseData base) {
		return mask(raw, base, true);
	}

	/**
	 * @param allowSmallNumbers оставлять малые целые 1..99 цифрами (для согласования числа в связном тексте).
	 *        Для динамических поверхностей (boss bar, sidebar, action bar, tab, имена/заголовки) лучше false:
	 *        тогда таймеры/счётчики заменяются плейсхолдерами и кэш не пересчитывается каждую секунду.
	 */
	public static MaskedText mask(String raw, BaseData base, boolean allowSmallNumbers) {
		String clean = TextNormalizer.clean(raw);
		if (clean.isEmpty()) return new MaskedText("", Map.of());
		List<Term> terms = new ArrayList<>();
		if (base != null) {
			for (String k : base.keepTerms) {
				if (k == null || k.isBlank()) continue;
				terms.add(new Term(k.toLowerCase(Locale.ROOT), null, true));
			}
		}
		// Длинные раньше коротких.
		terms.sort((a, b) -> {
			int c = Integer.compare(b.enLower.length(), a.enLower.length());
			if (c != 0) return c;
			return Boolean.compare(b.keep, a.keep);
		});
		Map<String, String> values = new LinkedHashMap<>();
		StringBuilder out = new StringBuilder(clean.length() + 16);
		int n = 0, k = 0, t = 0;
		int i = 0, len = clean.length();
		while (i < len) {
			char c = clean.charAt(i);
			if (c == '⟦') {
				int end = clean.indexOf('⟧', i + 1);
				if (end > i) {
					out.append(clean, i, end + 1);
					i = end + 1;
					continue;
				}
			}
			boolean beforeOk = i == 0 || !Character.isLetterOrDigit(clean.charAt(i - 1));
			Term matched = null;
			if (beforeOk) {
				char lc = Character.toLowerCase(c);
				for (Term term : terms) {
					int tl = term.enLower.length();
					if (tl == 0 || i + tl > len) continue;
					if (Character.toLowerCase(term.enLower.charAt(0)) != lc) continue;
					if (!clean.regionMatches(true, i, term.enLower, 0, tl)) continue;
					if (i + tl < len && Character.isLetterOrDigit(clean.charAt(i + tl))) continue;
					matched = term;
					break;
				}
			}
			if (matched != null) {
				int tl = matched.enLower.length();
				if (matched.keep) {
					String ph = "k" + k++;
					values.put(ph, clean.substring(i, i + tl));
					out.append('⟦').append(ph).append('⟧');
				} else {
					String ph = "t" + t++;
					values.put(ph, matched.value);
					out.append('⟦').append(ph).append('⟧');
				}
				i += tl;
				continue;
			}
			// Число (включая знак, разделители, суффиксы k/M/B и %)
			boolean startsNumber = Character.isDigit(c)
					|| ((c == '+' || c == '-') && i + 1 < len && Character.isDigit(clean.charAt(i + 1)));
			if (startsNumber) {
				int start = i;
				int j = i;
				if (clean.charAt(j) == '+' || clean.charAt(j) == '-') j++;
				boolean any = false;
				while (j < len && (Character.isDigit(clean.charAt(j)) || clean.charAt(j) == ',' || clean.charAt(j) == '.')) {
					if (Character.isDigit(clean.charAt(j))) any = true;
					j++;
				}
				if (any) {
					boolean hadSuffix = false, hadPercent = false;
					// Суффикс k/M/B/T — только если после него НЕ идёт буква/цифра: иначе «7th» (порядковый
					// номер дня в Custom Scoreboard) превращалось в «7t» + «h», а «m109BP» — в «109B» + «P».
					if (j < len && "kKmMbBtT".indexOf(clean.charAt(j)) >= 0
							&& (j + 1 >= len || !Character.isLetterOrDigit(clean.charAt(j + 1)))) {
						j++;
						hadSuffix = true;
					}
					if (j < len && clean.charAt(j) == '%') { j++; hadPercent = true; }
					String num = clean.substring(start, j);
					// Малые целые 1..99 без суффиксов/% оставляем цифрами: LLM согласует род/число
					// («1 монета», «2 монеты», «5 монет», «21 монета»). Большие числа/проценты/1k — плейсхолдеры.
					boolean smallPlain = allowSmallNumbers && !hadSuffix && !hadPercent && num.matches("[0-9]{1,2}");
					if (smallPlain) {
						int v = Integer.parseInt(num);
						if (v >= 1 && v <= 99) {
							out.append(num);
							i = j;
							continue;
						}
					}
					String ph = "n" + n++;
					values.put(ph, num);
					out.append('⟦').append(ph).append('⟧');
					i = j;
					continue;
				}
			}
			out.append(c);
			i++;
		}
		return new MaskedText(out.toString().trim(), values);
	}

	/** Проверка, что в переводе нет «сырых» плейсхолдеров, если их не было в исходнике. */
	public static boolean hasAnyPlaceholder(String s) {
		return s != null && s.contains("⟦") && s.contains("⟧");
	}
}
