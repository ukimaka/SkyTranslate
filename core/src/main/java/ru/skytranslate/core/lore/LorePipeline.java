package ru.skytranslate.core.lore;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Lore-конвейер: решает, какие строки переводить вместе (абзац), а какие — по отдельности
 * (статы, заголовки способностей, списки зачарований, редкости, разделители).
 *
 * Абзац переводится одним запросом (LLM видит контекст всех строк), а результат раскладывается
 * обратно по исходным строкам с сохранением количества строк и стилей каждой строки.
 * Это даёт связный русский текст и не ломает цвета/иконки, привязанные к строкам.
 */
public final class LorePipeline {
	private LorePipeline() {}

	private static final Pattern STAT_LIKE = Pattern.compile("^[^:]{1,42}:\\s*.*$");
	private static final Pattern ENCHANT_LIST = Pattern.compile("^[A-Za-z][A-Za-z '&-]{1,40}\\s+(?:I|II|III|IV|V|VI|VII|VIII|IX|X)$");
	private static final String BULLETS = "⁍•●▪◦◆◇▶►➤➢➣→✦✧★☆✪✫✬✭✮✯";
	private static final Pattern ABILITY_HEADER = Pattern.compile("^(?:Ability|Full Set Bonus|Tiered Bonus|2-Piece Set Bonus|Set Bonus|Piece Bonus|Extra Bonus|Everburning Bonus|Spirit Ability|Item Ability|Passive Ability|Right[- ]?Click|Left[- ]?Click|Shift|Sneak|Click)\\b.*$", Pattern.CASE_INSENSITIVE);

	public static boolean isBlank(String s) {
		return s == null || s.isBlank();
	}

	/**
	 * Заголовок способности/бонуса для группы «Способности». Не считаем способностью
	 * описательные строки «Click to ...» / «Click on ...».
	 */
	public static boolean isAbilityHeader(String plain) {
		if (plain == null) return false;
		String s = plain.trim();
		if (s.isEmpty()) return false;
		if (s.matches("(?i)^Click\\s+(to|on|for|here)\\b.*$")) return false;
		return ABILITY_HEADER.matcher(s).matches();
	}

	private static final Pattern SOULBOUND_LINE = Pattern.compile("(?i)^\\s*\\*+\\s*(?:co-?op\\s+)?soulbound\\s*\\*+\\s*$");

	/** Строка «* Soulbound *» / «* Co-op Soulbound *»: после неё добавляем пустую строку, чтобы «Й» редкости не касалась её. */
	public static boolean isSoulboundLine(String plain) {
		return plain != null && SOULBOUND_LINE.matcher(plain).matches();
	}

	/**
	 * Строка-список зачарований: «Sharpness V» или «Flowstate III, Compact IX, Cleave V».
	 * Нужна для строк, которые добавляют другие моды (SkyHanni enchant parsing): они не входят
	 * в оригинальный ItemLore, но это игровые зачарования, и их тоже нужно переводить.
	 */
	public static boolean isEnchantmentLine(String plain) {
		if (plain == null) return false;
		String s = plain.trim();
		if (s.isEmpty() || s.length() > 220) return false;
		if (s.indexOf(',') >= 0) {
			String[] parts = s.split(",");
			if (parts.length < 2 || parts.length > 10) return false;
			for (String part : parts) {
				if (!isSingleEnchant(part.trim(), true)) return false;
			}
			return true;
		}
		return isSingleEnchant(s, false);
	}

	private static boolean isSingleEnchant(String s, boolean inList) {
		if (!ENCHANT_LIST.matcher(s).matches()) return false;
		int cut = s.lastIndexOf(' ');
		if (cut <= 0) return false;
		String name = s.substring(0, cut).trim();
		if (name.length() < 3) return false;
		// Отсекаем обычные фразы вида «Talk to I» / «Use V»; в списке через запятую такие имена почти
		// не встречаются, а одиночное зачарование должно выглядеть как название, а не как фраза.
		String lower = name.toLowerCase(Locale.ROOT);
		for (String stop : new String[]{" to", " of", " the", " in", " on", " at", " for", " with", " and", " or", " by", " from", " is", " are", " use", " talk"}) {
			if (lower.endsWith(stop)) return false;
		}
		if (name.split("\\s+").length > 4) return false;
		return true;
	}

	/** Есть ли в строке маркер пункта списка (⁍, •, ● и т.п.). */
	private static boolean hasBullet(String line) {
		if (line == null) return false;
		String t = line.stripLeading();
		return !t.isEmpty() && BULLETS.indexOf(t.charAt(0)) >= 0;
	}

	/** Разбить перевод на n пунктов по маркерам списка (модель иногда склеивает пункты в одну строку). */
	private static List<String> splitByBullets(String translated, int n) {
		if (translated == null || translated.isBlank() || n <= 1) return null;
		List<Integer> starts = new ArrayList<>();
		for (int i = 0; i < translated.length(); i++) {
			char c = translated.charAt(i);
			if (BULLETS.indexOf(c) < 0) continue;
			// Маркер считаем началом пункта, только если перед ним начало строки/пробелы и он не внутри слова.
			int p = i - 1;
			while (p >= 0 && (translated.charAt(p) == ' ' || translated.charAt(p) == '\t')) p--;
			if (p < 0 || translated.charAt(p) == '\n' || translated.charAt(p) == '\r') starts.add(i);
		}
		if (starts.size() != n) return null;
		List<String> out = new ArrayList<>(n);
		for (int k = 0; k < n; k++) {
			int from = starts.get(k);
			int to = k + 1 < n ? starts.get(k + 1) : translated.length();
			String part = translated.substring(from, to).trim();
			if (part.isEmpty()) return null;
			out.add(part);
		}
		return out;
	}

	/** Строка, которую нельзя сливать с соседями в абзац. */
	public static boolean isStandalone(String plain) {
		if (plain == null) return true;
		String s = plain.trim();
		if (s.isEmpty()) return true;
		// Только цифры/символы/разделители.
		boolean hasLetter = false;
		int letters = 0, digits = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (Character.isLetter(c)) { hasLetter = true; letters++; }
			if (Character.isDigit(c)) digits++;
		}
		if (!hasLetter) return true;
		if (ABILITY_HEADER.matcher(s).matches()) return true;
		if (ENCHANT_LIST.matcher(s).matches()) return true;
		if (STAT_LIKE.matcher(s).matches() && s.indexOf(':') <= 42) {
			// "Health: +100", "Bonus: ...", "Requires: ..." — короткая метка до двоеточия.
			String label = s.substring(0, s.indexOf(':'));
			if (label.indexOf('.') < 0 && label.indexOf('!') < 0 && label.split("\\s+").length <= 5) return true;
		}
		// Редкость/тип/заголовок капсом: LEGENDARY DUNGEON SWORD, ENCHANTED BOOK.
		if (s.length() <= 70 && letters >= 3) {
			int upper = 0;
			for (int i = 0; i < s.length(); i++) {
				char c = s.charAt(i);
				if (Character.isLetter(c) && Character.isUpperCase(c)) upper++;
			}
			if (upper / (double) letters >= 0.75) return true;
		}
		return false;
	}

	/** Склеить строки абзаца для одного запроса. Переносы сохраняем, чтобы модель видела границы. */
	public static String joinParagraph(List<String> lines) {
		if (lines == null || lines.isEmpty()) return "";
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < lines.size(); i++) {
			if (i > 0) b.append('\n');
			b.append(lines.get(i).trim());
		}
		return b.toString();
	}

	/**
	 * Разложить перевод абзаца обратно по исходным строкам.
	 * Если модель сохранила количество строк — используем её разбиение;
	 * иначе делим слова пропорционально длине исходных строк. Количество строк всегда сохраняется.
	 */
	public static List<String> splitProportional(String translated, List<String> originalLines) {
		int n = originalLines == null ? 0 : originalLines.size();
		List<String> out = new ArrayList<>();
		if (n == 0) return out;
		String tr = translated == null ? "" : translated.trim();
		if (n == 1) {
			out.add(tr.replaceAll("\\s+", " ").trim());
			return out;
		}
		String[] raw = tr.split("\\R", -1);
		if (raw.length == n) {
			boolean allOk = true;
			for (String r : raw) if (r.trim().isEmpty()) { allOk = false; break; }
			if (allOk) {
				for (String r : raw) out.add(r.trim());
				return out;
			}
		}
		// Списки способностей: если модель склеила пункты в одну строку, режем по маркерам (⁍/•/…).
		boolean bullets = true;
		for (String line : originalLines) if (!hasBullet(line)) { bullets = false; break; }
		if (bullets) {
			List<String> byBullets = splitByBullets(tr, n);
			if (byBullets != null) return byBullets;
		}
		String[] words = tr.isEmpty() ? new String[0] : tr.split("\\s+");
		if (words.length == 0) {
			for (int i = 0; i < n; i++) out.add("");
			return out;
		}
		int[] w = new int[n];
		int total = 0;
		for (int i = 0; i < n; i++) {
			String line = originalLines.get(i) == null ? "" : originalLines.get(i).trim();
			w[i] = Math.max(1, line.isEmpty() ? 1 : line.split("\\s+").length);
			total += w[i];
		}
		int pos = 0;
		int cum = 0;
		for (int i = 0; i < n; i++) {
			cum += w[i];
			int target = i == n - 1 ? words.length : (int) Math.round(words.length * (cum / (double) total));
			target = Math.max(pos, Math.min(words.length, target));
			// Не оставляем пустых строк, если слов хватает.
			if (i < n - 1 && words.length - pos >= n - i) target = Math.max(target, pos + 1);
			StringBuilder b = new StringBuilder();
			for (int j = pos; j < target; j++) {
				if (b.length() > 0) b.append(' ');
				b.append(words[j]);
			}
			out.add(b.toString());
			pos = target;
		}
		// Если слов меньше, чем строк, последние получат пустые строки — лучше отдать остаток предпоследней.
		if (pos < words.length) {
			int last = n - 1;
			StringBuilder b = new StringBuilder(out.get(last));
			for (int j = pos; j < words.length; j++) {
				if (b.length() > 0) b.append(' ');
				b.append(words[j]);
			}
			out.set(last, b.toString());
		}
		return out;
	}
}
