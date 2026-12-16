package ru.skytranslate.core.text;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Текст, в котором числа и KEEP-термины заменены плейсхолдерами ⟦n0⟧/⟦k0⟧. */
public final class MaskedText {
	private static final Pattern PLACEHOLDER = Pattern.compile("⟦([nkt]\\d+)⟧");

	public final String masked;
	private final Map<String, String> values;
	public final boolean hasPlaceholders;

	public MaskedText(String masked, Map<String, String> values) {
		this.masked = masked;
		this.values = new LinkedHashMap<>(values);
		this.hasPlaceholders = !values.isEmpty();
	}

	/** Восстановить оригинальные числа/термины. null — ответ модели потерял или исказил плейсхолдер. */
	public String restore(String translation) {
		if (translation == null) return null;
		String t = translation.trim();
		if (values.isEmpty()) return TextNormalizer.stripStress(t);
		Matcher m = PLACEHOLDER.matcher(t);
		java.util.Set<String> seen = new java.util.HashSet<>();
		StringBuilder unknown = new StringBuilder();
		while (m.find()) {
			String key = m.group(1);
			if (!values.containsKey(key) || !seen.add(key)) {
				unknown.append(key).append(' ');
			}
		}
		// Каждый плейсхолдер должен встретиться ровно один раз.
		if (!unknown.isEmpty()) return null;
		for (String key : values.keySet()) {
			if (!seen.contains(key)) return null;
		}
		StringBuilder b = new StringBuilder(t.length() + 32);
		m.reset();
		int last = 0;
		while (m.find()) {
			b.append(t, last, m.start());
			b.append(values.get(m.group(1)));
			last = m.end();
		}
		b.append(t, last, t.length());
		String out = b.toString();
		// «Даёт ++125» / «+ +125» при исходном «+125»: модель иногда дублирует плюс.
		if (!masked.contains("++")) {
			String prev;
			do { prev = out; out = out.replaceAll("\\+\\s*\\+(?=\\s*\\d)", "+"); } while (!out.equals(prev));
		}
		return TextNormalizer.stripStress(out);
	}

	/** Для отладки: ключи и значения. */
	public Map<String, String> values() { return java.util.Collections.unmodifiableMap(values); }
}
