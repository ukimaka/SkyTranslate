package ru.skytranslate.core.text;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Дешёвая проверка согласованности описания способности с её названием.
 *
 * <p>В context тултипа после ручного перевода заголовок выглядит так:
 * {@code Способность: Сильное притяжение ПКМ [оригинал: Ability: Big Pull RIGHT CLICK]}.
 * Если в английской строке описания встречается слово из названия способности
 * (Pulling ← Pull), а в переводе нет общего корня русского названия (притяжение),
 * значит модель подменила термин способности статом/синонимом («Тяга моба»).</p>
 *
 * <p>Стоимость — один проход по строкам context и строке перевода, без сети и LLM.</p>
 */
public final class AbilityNameConsistency {
	private AbilityNameConsistency() {}

	public record NamedAbility(String original, String translated, Set<String> enWords, Set<String> ruPrefixes) {}

	private static final Pattern ABILITY_LINE = Pattern.compile(
			"(?im)^.*?Способность(?:\\s+предмета)?\\s*:\\s*([^\\n\\[]+?)\\s*\\[оригинал:\\s*([^\\n\\]]+?)\\]\\s*$");
	private static final Pattern RU_WORD = Pattern.compile("[А-Яа-яЁё]{4,}");
	private static final Pattern EN_WORD = Pattern.compile("[A-Za-z]{4,}");
	private static final Set<String> EN_STOP = Set.of(
			"ability", "passive", "active", "item", "pet", "right", "left", "click", "shift", "sneak",
			"hold", "while", "with", "from", "that", "this", "your", "on", "use");
	private static final Set<String> RU_STOP = Set.of("способность", "пассивная", "активная", "предмета", "питомца");

	public static List<NamedAbility> parse(String context) {
		List<NamedAbility> out = new ArrayList<>();
		if (context == null || context.isBlank()) return out;
		Matcher m = ABILITY_LINE.matcher(context);
		while (m.find()) {
			String ru = m.group(1) == null ? "" : m.group(1).trim();
			String orig = m.group(2) == null ? "" : m.group(2).trim();
			Set<String> en = new LinkedHashSet<>();
			String origName = orig.replaceFirst("(?i)^(?:passive\\s+|active\\s+|item\\s+|pet\\s+)?ability\\s*:\\s*", "");
			Matcher em = EN_WORD.matcher(origName);
			while (em.find()) {
				String w = em.group().toLowerCase(Locale.ROOT);
				if (w.length() >= 4 && !EN_STOP.contains(w)) en.add(w);
			}
			Set<String> ruPref = new LinkedHashSet<>();
			Matcher rm = RU_WORD.matcher(ru);
			while (rm.find()) {
				String w = rm.group().toLowerCase(Locale.ROOT);
				if (RU_STOP.contains(w)) continue;
				String st = TermValidator.stem(w);
				String base = st.length() >= 4 ? st : w;
				if (base.length() >= 4) ruPref.add(base.substring(0, Math.min(5, base.length())));
			}
			if (!en.isEmpty() && !ruPref.isEmpty()) out.add(new NamedAbility(orig, ru, en, ruPref));
		}
		return out;
	}

	/** Первая обнаруженная несогласованность или null. */
	public static String conflict(List<NamedAbility> abilities, String source, String translation) {
		if (abilities == null || abilities.isEmpty() || source == null || source.isBlank() || translation == null || translation.isBlank()) return null;
		Set<String> srcWords = new LinkedHashSet<>();
		Matcher sm = EN_WORD.matcher(source);
		while (sm.find()) {
			String w = sm.group().toLowerCase(Locale.ROOT);
			if (w.length() >= 4 && !EN_STOP.contains(w)) srcWords.add(w);
		}
		if (srcWords.isEmpty()) return null;
		String tr = translation.toLowerCase(Locale.ROOT).replace('ё', 'е');
		List<String> trWords = new ArrayList<>();
		Matcher tm = RU_WORD.matcher(tr);
		while (tm.find()) trWords.add(tm.group());
		for (NamedAbility ab : abilities) {
			boolean matched = false;
			for (String sw : srcWords) {
				for (String ew : ab.enWords()) {
					if (sw.startsWith(ew) || (sw.length() >= 4 && ew.startsWith(sw))) { matched = true; break; }
				}
				if (matched) break;
			}
			if (!matched) continue;
			boolean usesAbilityTerm = false;
			for (String p : ab.ruPrefixes()) {
				for (String tw : trWords) {
					if (tw.startsWith(p)) { usesAbilityTerm = true; break; }
				}
				if (usesAbilityTerm) break;
			}
			if (!usesAbilityTerm) {
				return "в описании способности использован другой термин вместо названия «" + ab.translated()
						+ "» (оригинал " + ab.original() + "); используй тот же термин, что в названии способности: "
						+ "Big Pull → Сильное притяжение → «Притяжение моба…», а не «Тяга моба…»";
			}
		}
		return null;
	}
}
