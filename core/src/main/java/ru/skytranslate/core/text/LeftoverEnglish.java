package ru.skytranslate.core.text;

import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.service.TranslationKind;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Дешёвая проверка «остатков английского» в переводе описаний/способностей (без LLM и без словарей):
 * ловит полупереведённые строки вроде «Take 29.4% less damage from эндер-мобов…».
 *
 * <p>Правила намеренно консервативные, чтобы не гонять модель зря: проверяются только
 * LORE_LINE/ITEM_LORE/ABILITY/ENCHANTMENT; KEEP-термины, аббревиатуры (DPS, MVP, GEXP), римские
 * цифры, числа, URL/команды и одиночные имена собственные (Plasmaflux, SkyBlock) не считаются
 * ошибкой. Ошибкой считается 2+ значимых английских слова или одно слово в строке без кириллицы
 * (либо одно слово с маленькой буквы). Стоимость — один проход по строке без аллокаций сети.</p>
 */
public final class LeftoverEnglish {
	private LeftoverEnglish() {}

	private static final Pattern LATIN = Pattern.compile("[A-Za-z][A-Za-z'_-]{1,}");
	private static final Pattern URL = Pattern.compile("https?://\\S+");
	private static final Pattern COMMAND = Pattern.compile("(?<!\\p{L})/[A-Za-z][A-Za-z0-9_-]*");
	private static final Pattern PLACEHOLDER = Pattern.compile("⟦[^⟧]*⟧");
	private static final Set<String> BRANDS = Set.of(
			"skyblock", "hypixel", "minecraft", "fabric", "spigot", "bukkit", "mojang", "discord", "youtube", "twitch");

	/** Нужно ли вообще проверять этот вид перевода. */
	public static boolean applies(TranslationKind kind) {
		return kind == TranslationKind.LORE_LINE || kind == TranslationKind.ITEM_LORE
				|| kind == TranslationKind.ABILITY || kind == TranslationKind.ENCHANTMENT;
	}

	/** Значимые остатки английского; пустой список — перевод чистый. */
	public static List<String> find(String source, String translation, TranslationKind kind, BaseData base) {
		if (translation == null || translation.isBlank() || source == null || source.isBlank()) return List.of();
		if (!applies(kind)) return List.of();
		String cleaned = PLACEHOLDER.matcher(translation).replaceAll(" ");
		cleaned = URL.matcher(cleaned).replaceAll(" ");
		cleaned = COMMAND.matcher(cleaned).replaceAll(" ");
		Set<String> out = new LinkedHashSet<>();
		Matcher m = LATIN.matcher(cleaned);
		while (m.find()) {
			String w = m.group();
			if (w.length() <= 2) continue;
			if (w.chars().anyMatch(Character::isDigit)) continue;
			if (isAcronym(w)) continue;
			if (BRANDS.contains(w.toLowerCase(Locale.ROOT))) continue;
			if (base != null && base.isKeepTerm(w)) continue;
			if (!containsWord(source, w)) continue;
			out.add(w);
		}
		if (out.isEmpty()) return List.of();
		// Любое оставшееся английское слово из исходника (кроме KEEP/брендов/аббревиатур/чисел/URL)
		// считается недоработкой — в том числе одиночное имя вроде Plasmaflux. Иначе «Эффект сферы:
		// Plasmaflux» так и оставался бы полупереведённым.
		List<String> list = new ArrayList<>(out);
		list.sort(String.CASE_INSENSITIVE_ORDER);
		return list;
	}

	public static boolean hasSubstantial(String source, String translation, TranslationKind kind, BaseData base) {
		return !find(source, translation, kind, base).isEmpty();
	}

	/**
	 * Стоит ли отклонять ответ после ретрая. Одиночное имя собственное (Plasmaflux) в строке
	 * с русским текстом не блокируем: модель может законно оставить его латиницей; всё остальное
	 * (2+ английских слова, слово с маленькой буквы, строка без кириллицы) — блокируем.
	 */
	public static boolean isBlocking(String source, String translation, TranslationKind kind, BaseData base) {
		List<String> left = find(source, translation, kind, base);
		if (left.isEmpty()) return false;
		if (left.size() == 1 && Character.isUpperCase(left.get(0).charAt(0)) && hasCyrillic(translation)) return false;
		return true;
	}

	private static boolean hasCyrillic(String s) {
		if (s == null) return false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if ((c >= '\u0400' && c <= '\u04FF') || c == '\u0401' || c == '\u0451') return true;
		}
		return false;
	}

	private static boolean isAcronym(String w) {
		if (w.length() > 8) return false;
		for (int i = 0; i < w.length(); i++) {
			char c = w.charAt(i);
			if (c >= 'a' && c <= 'z') return false;
		}
		return true;
	}

	private static boolean containsWord(String source, String word) {
		try {
			return Pattern.compile("(?i)(?<![A-Za-z])" + Pattern.quote(word) + "(?![A-Za-z])").matcher(source).find();
		} catch (Exception e) {
			return false;
		}
	}
}
