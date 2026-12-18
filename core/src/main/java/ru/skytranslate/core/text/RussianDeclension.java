package ru.skytranslate.core.text;

import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.service.TranslationKind;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Склонение русских названий характеристик (статов) по контексту английского исходника.
 *
 * <p>Зачем: термины из базы предпереводятся в именительном падеже («Скорость добычи»,
 * «Обучаемость бою», «Удача охотника»), а в строках вида «Grants +250% Mining Speed»,
 * «Gain +45 Combat Wisdom», «Ability: Mining Speed Boost» нужен родительный падеж, после
 * «Increases Mining Speed» — винительный. Модель не всегда склоняет длинные составные
 * названия, поэтому падеж определяется детерминированно по английскому окружению термина:
 * один проход, без сети и без LLM.</p>
 *
 * <p>Правила контекста: количество/процент/«+N»/«-N»/«less|more» перед термином → родительный;
 * «Boost/Increase/Reduction/...» после термина → родительный; глагол увеличения/получения/... перед
 * термином → винительный; отдельная строка-характеристика «Mining Speed: +250» → именительный.</p>
 */
public final class RussianDeclension {
	private RussianDeclension() {}

	public enum Case { NOMINATIVE, GENITIVE, ACCUSATIVE }

	/** Виды строк, где статы живут в связном тексте и требуют падежа. */
	public static boolean applies(TranslationKind kind) {
		return kind == TranslationKind.LORE_LINE || kind == TranslationKind.ITEM_LORE
				|| kind == TranslationKind.ABILITY || kind == TranslationKind.ENCHANTMENT
				|| kind == TranslationKind.CHAT_NPC || kind == TranslationKind.QUEST
				|| kind == TranslationKind.SIGN;
	}

	private static final Set<String> DETERMINERS = Set.of(
			"your", "the", "all", "its", "their", "our", "my", "his", "her", "this", "that",
			"these", "those", "some", "any", "base", "total", "flat", "additional", "extra", "bonus");
	private static final Set<String> VERBS = Set.of(
			"increase", "increases", "increasing", "decrease", "decreases", "decreasing",
			"reduce", "reduces", "reducing", "boost", "boosts", "boosting", "raise", "raises", "raising",
			"lower", "lowers", "lowering", "add", "adds", "adding", "grant", "grants", "granting",
			"gain", "gains", "gaining", "give", "gives", "giving", "provide", "provides", "providing",
			"deal", "deals", "dealing", "take", "takes", "taking", "receive", "receives", "receiving",
			"get", "gets", "getting", "lose", "loses", "losing", "cost", "costs", "costing",
			"has", "have", "having", "apply", "applies", "applying", "multiply", "multiplies", "multiplying",
			"double", "doubles", "doubling", "triple", "triples", "tripling");
	private static final Set<String> COMPARATIVES = Set.of("less", "more", "fewer", "greater", "higher", "lower");
	private static final Set<String> AFTER_NOUN = Set.of(
			"boost", "boosts", "increase", "increases", "reduction", "reductions", "decrease", "decreases",
			"gain", "gains", "bonus", "bonuses", "penalty", "penalties", "drain", "drains", "cost", "costs");

	/** Количество + до 5 не-буквенных символов (пробелы, иконки ☯//) + необязательное «less/more». */
	private static final Pattern QTY_PREFIX = Pattern.compile(
			"(?:[+\\-−]?(?:\\d[\\d.,]*\\s*(?:%|x|×)?|⟦[^⟧]+⟧|\\{[^}]+\\}))[^\\p{L}\\p{N}]{0,5}(?:(?:less|more|fewer|greater|higher|lower|extra|additional|bonus)\\s+)?$",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static final Map<String, String> SPECIAL_GEN = Map.of(
			"сердца", "сердец",
			"время", "времени");
	private static final Map<String, String> SPECIAL_ACC = Map.of(
			"сердца", "сердца",
			"время", "время");

	/** Падеж термина по английскому исходнику (позиция начала и конца термина). */
	public static Case caseFor(String source, int termStart, int termEnd) {
		if (source == null || termStart < 0 || termEnd > source.length() || termStart > termEnd) return Case.NOMINATIVE;
		String before = source.substring(Math.max(0, termStart - 36), termStart).toLowerCase(Locale.ROOT);
		String after = source.substring(termEnd, Math.min(source.length(), termEnd + 28)).toLowerCase(Locale.ROOT);
		if (QTY_PREFIX.matcher(before).find()) return Case.GENITIVE;
		String beforeTrim = stripTrailingNonWord(before);
		if (!beforeTrim.isEmpty()) {
			String[] words = beforeTrim.split("\\s+");
			if (COMPARATIVES.contains(words[words.length - 1])) return Case.GENITIVE;
		}
		String afterHead = firstWord(after);
		if (afterHead != null && AFTER_NOUN.contains(afterHead)) return Case.GENITIVE;
		String tail = stripTrailingNonWord(before);
		if (!tail.isEmpty()) {
			String[] words = tail.split("\\s+");
			int i = words.length - 1;
			while (i >= 0 && DETERMINERS.contains(words[i])) i--;
			if (i >= 0 && VERBS.contains(words[i])) return Case.ACCUSATIVE;
		}
		return Case.NOMINATIVE;
	}

	/** Форма названия характеристики в нужном падеже (с сохранением заглавной первой буквы). */
	public static String form(String ru, Case c) {
		if (ru == null || ru.isBlank() || c == null || c == Case.NOMINATIVE) return ru == null ? "" : ru.trim();
		String phrase = ru.trim();
		String[] tokens = phrase.split("\\s+");
		int noun = nounIndex(tokens);
		if (noun < 0) return phrase;
		boolean genitive = c == Case.GENITIVE;
		StringBuilder out = new StringBuilder(phrase.length() + 12);
		for (int i = 0; i < tokens.length; i++) {
			if (i > 0) out.append(' ');
			String t = tokens[i];
			if (i < noun) out.append(adjective(t, genitive));
			else if (i == noun) out.append(noun(t, genitive));
			else out.append(t);
		}
		return out.toString();
	}

	/** Сразу после термина идёт английский «голова» составного названия (Boost/Increase/Gain…). */
	public static boolean followedByCompoundHead(String source, int termEnd) {
		if (source == null || termEnd < 0 || termEnd > source.length()) return false;
		String after = source.substring(termEnd, Math.min(source.length(), termEnd + 28)).toLowerCase(Locale.ROOT);
		String head = firstWord(after);
		return head != null && AFTER_NOUN.contains(head);
	}

	public static String genitive(String ru) { return form(ru, Case.GENITIVE); }
	public static String accusative(String ru) { return form(ru, Case.ACCUSATIVE); }

	public static String lowerFirst(String s) {
		if (s == null || s.isEmpty()) return s == null ? "" : s;
		return Character.toLowerCase(s.charAt(0)) + s.substring(1);
	}

	public static String upperFirst(String s) {
		if (s == null || s.isEmpty()) return s == null ? "" : s;
		return Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}

	/**
	 * Пост-коррекция готового перевода: если в исходнике у характеристики падеж не именительный,
	 * а модель оставила именительный/другую форму — заменяем на нужную (с учётом регистра места).
	 * Возвращает исходную строку, если менять нечего. Стоимость — один проход по статам базы.
	 */
	public static String fixStatCases(BaseData base, String source, String translation) {
		if (base == null || source == null || source.isBlank() || translation == null || translation.isBlank()) return translation;
		String lower = source.toLowerCase(Locale.ROOT);
		List<Map.Entry<String, String>> stats = new ArrayList<>(base.statTerms());
		stats.sort((a, b) -> Integer.compare(b.getKey().length(), a.getKey().length()));
		boolean[] covered = new boolean[Math.max(1, lower.length())];
		String out = translation;
		for (Map.Entry<String, String> e : stats) {
			String en = e.getKey();
			String ru = e.getValue();
			if (en == null || ru == null || ru.isBlank() || en.isBlank()) continue;
			int idx = findEnglish(lower, en, covered);
			if (idx < 0) continue;
			int end = idx + en.length();
			for (int i = idx; i < end; i++) covered[i] = true;
			Case c = caseFor(source, idx, end);
			if (c == Case.NOMINATIVE) continue;
			out = replaceForms(base, out, ru, c);
		}
		return out;
	}

	private static String replaceForms(BaseData base, String translation, String ru, Case c) {
		LinkedHashSet<String> forms = new LinkedHashSet<>();
		forms.add(ru);
		forms.add(genitive(ru));
		forms.add(accusative(ru));
		List<String> list = new ArrayList<>(forms);
		list.sort((a, b) -> Integer.compare(b.length(), a.length()));
		StringBuilder alt = new StringBuilder();
		for (String f : list) {
			if (f == null || f.isBlank()) continue;
			if (alt.length() > 0) alt.append('|');
			alt.append(Pattern.quote(f).replace("\\ ", "\\\\s+"));
		}
		if (alt.length() == 0) return translation;
		Pattern p = Pattern.compile("(?iu)(?<![\\p{L}])(" + alt + ")(?![\\p{L}])");
		String target = form(ru, c);
		Matcher m = p.matcher(translation);
		StringBuilder sb = new StringBuilder();
		boolean changed = false;
		while (m.find()) {
			// Меняем форму только если в русском переводе перед термином есть маркер нужного падежа
			// (число/процент/«Ускорение…» для родительного; глагол «увеличивает…» для винительного).
			// Если модель перестроила фразу и термин стал подлежащим («Получаемый урон … снижается на 29.4%»),
			// не трогаем его: именительный там грамматически верен.
			if (!hasTriggerBefore(translation, m.start(), c)) {
				m.appendReplacement(sb, Matcher.quoteReplacement(m.group()));
				continue;
			}
			String repl = adjustCase(target, translation, m.start());
			if (!repl.equals(m.group())) changed = true;
			m.appendReplacement(sb, Matcher.quoteReplacement(repl));
		}
		if (!changed) return translation;
		m.appendTail(sb);
		return sb.toString();
	}

	private static final Pattern RU_GEN_PREFIX = Pattern.compile(
			"(?:[+\\-−]?(?:\\d[\\d.,]*\\s*%?|⟦[^⟧]+⟧|\\{[^}]+\\})[^\\p{L}\\p{N}]{0,5}"
					+ "|(?:ускорени|увеличени|снижени|повышени|прирост|рост|бонус|дополнительн|кажд|сумм)\\p{L}*[^\\p{L}\\p{N}]*(?:ваш|сво|всей|всех|полной|базовой|текущей)?[^\\p{L}\\p{N}]*"
					+ "|(?:меньше|больше)[^\\p{L}\\p{N}]*)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern RU_ACC_PREFIX = Pattern.compile(
			"(?:ускоря|увеличива|повыша|снижа|уменьша|замедля|усилива|ослабля|даря|даёт|дает|получа|нанося|нанос|умножа|умнож|добавля|добавл|прибавля|прибавл)\\p{L}*"
					+ "[^\\p{L}\\p{N}]*(?:(?:ваш|сво|весь|всю|все|этот|эту|данн)\\p{L}*[^\\p{L}\\p{N}]*)?$",
			Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

	private static boolean hasTriggerBefore(String full, int matchStart, Case c) {
		String before = StyleMarkup.strip(full.substring(Math.max(0, matchStart - 80), matchStart)).toLowerCase(Locale.ROOT);
		if (before.length() > 80) before = before.substring(before.length() - 80);
		if (c == Case.GENITIVE) return RU_GEN_PREFIX.matcher(before).find();
		if (c == Case.ACCUSATIVE) return RU_ACC_PREFIX.matcher(before).find();
		return false;
	}

	private static String adjustCase(String target, String full, int matchStart) {
		if (target.isEmpty()) return target;
		String before = StyleMarkup.strip(full.substring(0, Math.max(0, matchStart)));
		int i = before.length() - 1;
		while (i >= 0 && Character.isWhitespace(before.charAt(i))) i--;
		boolean sentenceStart = i < 0 || ".!?".indexOf(before.charAt(i)) >= 0;
		return sentenceStart ? upperFirst(target) : lowerFirst(target);
	}

	private static int findEnglish(String lower, String en, boolean[] covered) {
		int from = 0;
		while (true) {
			int idx = lower.indexOf(en, from);
			if (idx < 0) return -1;
			from = idx + 1;
			int end = idx + en.length();
			boolean boundaryBefore = idx == 0 || !isAsciiLetter(lower.charAt(idx - 1));
			boolean boundaryAfter = end >= lower.length() || !isAsciiLetter(lower.charAt(end));
			if (!boundaryBefore || !boundaryAfter) continue;
			boolean overlap = false;
			for (int i = idx; i < end && i < covered.length; i++) if (covered[i]) { overlap = true; break; }
			if (!overlap) return idx;
		}
	}

	private static boolean isAsciiLetter(char c) {
		return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
	}

	private static String stripTrailingNonWord(String s) {
		int end = s.length();
		while (end > 0) {
			char c = s.charAt(end - 1);
			if (Character.isLetterOrDigit(c)) break;
			end--;
		}
		return s.substring(0, end).trim();
	}

	private static String firstWord(String s) {
		int i = 0;
		while (i < s.length() && !Character.isLetter(s.charAt(i))) i++;
		if (i >= s.length()) return null;
		int j = i;
		while (j < s.length() && Character.isLetter(s.charAt(j))) j++;
		return s.substring(i, j).toLowerCase(Locale.ROOT);
	}

	private static int nounIndex(String[] tokens) {
		for (int i = 0; i < tokens.length; i++) {
			String t = tokens[i];
			if (t == null || t.isBlank()) continue;
			if (isAbbreviation(t) || isAdjective(t)) continue;
			return i;
		}
		return -1;
	}

	private static boolean isAbbreviation(String t) {
		return t.endsWith(".") || (t.length() <= 4 && t.equals(t.toUpperCase(Locale.ROOT)) && !t.chars().anyMatch(Character::isLowerCase));
	}

	private static boolean isAdjective(String t) {
		String l = t.toLowerCase(Locale.ROOT);
		// -ые/-ие не считаем прилагательными: на -ие заканчиваются существительные
		// «везение», «здоровье» (нет), «дыхание», «давление», «поглощение», «цветение».
		return l.endsWith("ая") || l.endsWith("яя") || l.endsWith("ое") || l.endsWith("ее")
				|| l.endsWith("ый") || l.endsWith("ий") || l.endsWith("ой");
	}

	private static String adjective(String token, boolean genitive) {
		String l = token.toLowerCase(Locale.ROOT);
		if (genitive) {
			if (l.endsWith("ая")) {
				boolean soft = l.startsWith("общ") || l.endsWith("щая") || l.endsWith("жая") || l.endsWith("шая") || l.endsWith("чая");
				return token.substring(0, token.length() - 2) + (soft ? "ей" : "ой");
			}
			if (l.endsWith("яя")) return token.substring(0, token.length() - 2) + "ей";
			if (l.endsWith("ое")) return token.substring(0, token.length() - 2) + "ого";
			if (l.endsWith("ее")) return token.substring(0, token.length() - 2) + "его";
			if (l.endsWith("ый")) return token.substring(0, token.length() - 2) + "ого";
			if (l.endsWith("ий")) return token.substring(0, token.length() - 2) + "его";
			if (l.endsWith("ой")) return token.substring(0, token.length() - 2) + "ого";
			if (l.endsWith("ые")) return token.substring(0, token.length() - 2) + "ых";
			if (l.endsWith("ие")) return token.substring(0, token.length() - 2) + "их";
			return token;
		}
		if (l.endsWith("ая")) return token.substring(0, token.length() - 2) + "ую";
		if (l.endsWith("яя")) return token.substring(0, token.length() - 2) + "юю";
		return token;
	}

	private static String noun(String token, boolean genitive) {
		String l = token.toLowerCase(Locale.ROOT);
		if (genitive && SPECIAL_GEN.containsKey(l)) return matchCase(token, SPECIAL_GEN.get(l));
		if (!genitive && SPECIAL_ACC.containsKey(l)) return matchCase(token, SPECIAL_ACC.get(l));
		if (l.endsWith("а")) {
			String stem = token.substring(0, token.length() - 1);
			if (genitive) {
				char prev = stem.isEmpty() ? ' ' : Character.toLowerCase(stem.charAt(stem.length() - 1));
				char ending = "гкхжшщч".indexOf(prev) >= 0 ? 'и' : 'ы';
				return stem + ending;
			}
			return stem + "у";
		}
		if (l.endsWith("я")) {
			String stem = token.substring(0, token.length() - 1);
			return stem + (genitive ? "и" : "ю");
		}
		if (l.endsWith("ь")) return genitive ? token.substring(0, token.length() - 1) + "и" : token;
		if (l.endsWith("й")) return genitive ? token.substring(0, token.length() - 1) + "я" : token;
		if (l.endsWith("о")) return genitive ? token.substring(0, token.length() - 1) + "а" : token;
		if (l.endsWith("е")) return genitive ? token.substring(0, token.length() - 1) + "я" : token;
		return genitive ? token + "а" : token;
	}

	private static String matchCase(String original, String lowerForm) {
		if (original == null || original.isEmpty() || lowerForm == null || lowerForm.isEmpty()) return lowerForm;
		return Character.isUpperCase(original.charAt(0)) ? upperFirst(lowerForm) : lowerForm;
	}
}
