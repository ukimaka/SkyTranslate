package ru.skytranslate.mc;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import ru.skytranslate.core.text.StyleMarkup;
import ru.skytranslate.core.text.TextNormalizer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Перенос перевода на Component с сохранением форматирования SkyBlock.
 *
 * <p>Что сохраняется:
 * <ul>
 *   <li>legacy-коды § (цвета, жирный/курсив/подчёркивание/зачёркивание, §x hex, §r) — парсятся в стили и никогда не уходят в LLM;</li>
 *   <li>цвета/стили каждого сегмента: привязка идёт по «якорям» (числа, латинские имена/термины, иконки), а не пропорционально всей строке;</li>
 *   <li>иконки и декор по краям строки (❤, ✦, ✪, ✎, ❈, кастомные глифы, скобки, звёзды, знаки препинания) — переносятся дословно со своими стилями;</li>
 *   <li>внутренние иконки, потерянные моделью, возвращаются рядом с ближайшим якорем;</li>
 *   <li>click/hover-события, шрифт, bold/italic и т.п. — из исходных стилей (hover в чате управляется Alt).</li>
 * </ul>
 *
 * <p>Если строка состоит только из декора (▬▬▬▬, ------), она остаётся оригинальной.
 */
public final class ComponentTranslator {
	private ComponentTranslator() {}

	public record Run(String text, Style style) {}

	private static final Pattern NUM = Pattern.compile("[+\\-]?(?:\\d[\\d,.]*)(?:[kKmMbBtT%])?");
	private static final Pattern LATIN = Pattern.compile("[A-Za-z][A-Za-z0-9_'\\-]*");
	private static final Pattern KEY_ORIG = Pattern.compile("(?i)(?<![A-Za-z0-9])(?:RIGHT[- ]?CLICK|LEFT[- ]?CLICK|SHIFT|SNEAK|CTRL|CLICK)(?:\\s*\\+\\s*[A-Za-z0-9]+)?(?![A-Za-z0-9])");
	private static final Pattern KEY_TRANS = Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])(?:ПКМ|ЛКМ|RIGHT[- ]?CLICK|LEFT[- ]?CLICK|SHIFT|СНИК|ПРИСЕД|С ПРИСЕДОМ|CTRL|КЛИК)(?:\\s*\\+\\s*[\\p{L}\\p{N}]+)?(?![\\p{L}\\p{N}])");
	private static final String ROMAN = "IVXLC";

	public static String plain(Component c) {
		return c == null ? "" : c.getString();
	}

	// ------------------------------------------------------------------ flatten

	/** Собрать стилевые сегменты с учётом наследования стилей и legacy-кодов §. */
	public static List<Run> flatten(Component c) {
		List<Run> runs = new ArrayList<>();
		if (c == null) return runs;
		try {
			c.visit((style, text) -> {
				if (text != null && !text.isEmpty()) appendLegacy(text, style == null ? Style.EMPTY : style, runs);
				return Optional.empty();
			}, Style.EMPTY);
		} catch (Throwable t) {
			runs.clear();
			appendLegacy(c.getString(), c.getStyle() == null ? Style.EMPTY : c.getStyle(), runs);
		}
		if (runs.isEmpty()) {
			String s = c.getString();
			if (s != null && !s.isEmpty()) appendLegacy(s, c.getStyle() == null ? Style.EMPTY : c.getStyle(), runs);
		}
		return runs;
	}

	/** Разобрать legacy-строку с §-кодами в стилевые сегменты поверх base-стиля. */
	private static void appendLegacy(String text, Style base, List<Run> out) {
		Style curBase = base == null ? Style.EMPTY : base;
		if (text.indexOf('\u00a7') < 0) {
			out.add(new Run(text, curBase));
			return;
		}
		Style cur = curBase;
		StringBuilder buf = new StringBuilder();
		int i = 0, len = text.length();
		while (i < len) {
			char c = text.charAt(i);
			if (c == '\u00a7' && i + 1 < len) {
				char code = Character.toLowerCase(text.charAt(i + 1));
				if (code == 'x') {
					int j = i + 2;
					StringBuilder hex = new StringBuilder();
					while (j + 1 < len && text.charAt(j) == '\u00a7' && hex.length() < 6) {
						hex.append(Character.toLowerCase(text.charAt(j + 1)));
						j += 2;
					}
					if (hex.length() == 6 && hex.toString().matches("[0-9a-f]{6}")) {
						flush(buf, cur, out);
						cur = cur.withColor(Integer.parseInt(hex.toString(), 16));
						i = j;
						continue;
					}
				}
				Style next = applyLegacyCode(cur, code);
				if (next != null) {
					flush(buf, cur, out);
					cur = next;
					i += 2;
					continue;
				}
				// Неизвестный код — просто выбрасываем § и символ.
				i += 2;
				continue;
			}
			buf.append(c);
			i++;
		}
		flush(buf, cur, out);
	}

	private static Style applyLegacyCode(Style cur, char code) {
		switch (code) {
			case 'k': return cur.withObfuscated(true);
			case 'l': return cur.withBold(true);
			case 'm': return cur.withStrikethrough(true);
			case 'n': return cur.withUnderlined(true);
			case 'o': return cur.withItalic(true);
			case 'r': return Style.EMPTY;
			default:
				ChatFormatting f = ChatFormatting.getByCode(code);
				return f == null ? null : cur.withColor(f);
		}
	}

	private static void flush(StringBuilder buf, Style style, List<Run> out) {
		if (buf.length() == 0) return;
		out.add(new Run(buf.toString(), style));
		buf.setLength(0);
	}

	private static Style sanitize(Style s, boolean stripHover, Component hoverOriginal) {
		Style out = s == null ? Style.EMPTY : s;
		if (stripHover) out = out.withHoverEvent(null);
		if (hoverOriginal != null) out = out.withHoverEvent(new HoverEvent.ShowText(hoverOriginal));
		return out;
	}

	/** Жирная кириллица с «ф» в шрифте/ресурспаке схлопывает просветы буквы — снимаем жирность у такого фрагмента. */
	private static MutableComponent styledLiteral(String text, Style style, boolean stripHover, Component hoverOriginal) {
		Style out = sanitize(style, stripHover, hoverOriginal);
		if (out.isBold() && text != null && (text.indexOf('ф') >= 0 || text.indexOf('Ф') >= 0)) {
			out = out.withBold(false);
		}
		return Component.literal(text).withStyle(out);
	}

	// ------------------------------------------------------------------ rebuild

	/** Результат кодирования исходных строк в стилевую разметку для LLM. */
	public record StyleMarkupData(String markup, Map<String, Style> styles, Map<String, String> icons) {}

	private static final Pattern STYLE_MARKER = Pattern.compile("⟦(/?)s(\\d+)⟧");

	/**
	 * Закодировать исходные строки в разметку ⟦sN⟧…⟦/sN⟧ (стиль каждого фрагмента хранится по id).
	 * Возвращает null для «радужных» строк, где смена стиля почти на каждом символе — их
	 * размечать бессмысленно, останется старая пословная раскраска.
	 */
	public static StyleMarkupData encodeMarkup(List<Component> originals) {
		if (originals == null || originals.isEmpty()) return null;
		StringBuilder text = new StringBuilder();
		List<Style> charStyles = new ArrayList<>();
		Style lastStyle = Style.EMPTY;
		int iconCount = 0;
		Map<String, String> icons = new LinkedHashMap<>();
		for (int li = 0; li < originals.size(); li++) {
			Component c = originals.get(li);
			if (li > 0) {
				text.append('\n');
				charStyles.add(lastStyle);
			}
			if (c == null) continue;
			for (Run r : flatten(c)) {
				if (r.text().isEmpty()) continue;
				if (r.text().indexOf('⟦') >= 0 || r.text().indexOf('⟧') >= 0) return null;
				Style st = r.style() == null ? Style.EMPTY : r.style();
				String rt = r.text();
				for (int i = 0; i < rt.length(); ) {
					int cp = rt.codePointAt(i);
					if (isIcon(cp)) {
						String glyph = new String(Character.toChars(cp));
						String key = "i" + (iconCount++);
						icons.put(key, glyph);
						String ph = "⟦" + key + "⟧";
						for (int k = 0; k < ph.length(); k++) {
							text.append(ph.charAt(k));
							charStyles.add(st);
						}
						i += Character.charCount(cp);
					} else {
						text.append((char) cp);
						charStyles.add(st);
						i += Character.charCount(cp);
					}
				}
				lastStyle = st;
			}
		}
		if (text.length() == 0 || charStyles.isEmpty()) return null;
		int runCount = 1;
		for (int i = 1; i < charStyles.size(); i++) if (!charStyles.get(i).equals(charStyles.get(i - 1))) runCount++;
		int totalChars = text.length();
		if (runCount >= 3 && totalChars <= (runCount + 1) * 1.5) return null; // градиент/радуга
		Map<String, Style> styles = new LinkedHashMap<>();
		StringBuilder out = new StringBuilder();
		int id = 0, start = 0;
		while (start < charStyles.size()) {
			int end = start + 1;
			while (end < charStyles.size() && charStyles.get(end).equals(charStyles.get(start))) end++;
			String key = "s" + (id++);
			styles.put(key, charStyles.get(start));
			out.append('⟦').append(key).append('⟧').append(text, start, end).append("⟦/").append(key).append('⟧');
			start = end;
		}
		return new StyleMarkupData(out.toString(), styles, icons);
	}

	private record Decoded(String plain, Style[] styles) {}

	private static Decoded decodeMarkup(String markup, Map<String, Style> styles, Map<String, String> icons) {
		StringBuilder plain = new StringBuilder();
		List<Style> styleList = new ArrayList<>();
		java.util.ArrayDeque<String> open = new java.util.ArrayDeque<>();
		String src = TextNormalizer.stripFormatting(markup == null ? "" : markup);
		Matcher m = STYLE_MARKER.matcher(src);
		int last = 0;
		while (m.find()) {
			appendWithStyle(src, last, m.start(), open, styles, plain, styleList);
			if (!m.group(1).isEmpty()) {
				String id = "s" + m.group(2);
				if (!open.isEmpty() && open.peek().equals(id)) open.pop();
				else if (!open.isEmpty()) open.pop();
			} else {
				open.push("s" + m.group(2));
			}
			last = m.end();
		}
		appendWithStyle(src, last, src.length(), open, styles, plain, styleList);
		Style[] arr = new Style[styleList.size()];
		for (int i = 0; i < arr.length; i++) arr[i] = styleList.get(i) == null ? Style.EMPTY : styleList.get(i);
		Decoded d = new Decoded(plain.toString(), arr);
		return expandIcons(d, icons);
	}

	private static Decoded expandIcons(Decoded d, Map<String, String> icons) {
		if (icons == null || icons.isEmpty() || d.plain().indexOf("⟦i") < 0) return d;
		StringBuilder plain = new StringBuilder();
		List<Style> styles = new ArrayList<>();
		String s = d.plain();
		for (int i = 0; i < s.length(); ) {
			if (s.charAt(i) == '⟦') {
				int end = s.indexOf('⟧', i + 1);
				if (end > i) {
					String key = s.substring(i + 1, end);
					String glyph = icons.get(key);
					if (glyph != null) {
						Style st = styleAt(d.styles(), i);
						for (int k = 0; k < glyph.length(); k++) {
							plain.append(glyph.charAt(k));
							styles.add(st);
						}
						i = end + 1;
						continue;
					}
				}
			}
			plain.append(s.charAt(i));
			styles.add(styleAt(d.styles(), i));
			i++;
		}
		Style[] arr = new Style[styles.size()];
		for (int i = 0; i < arr.length; i++) arr[i] = styles.get(i);
		return new Decoded(plain.toString(), arr);
	}

	private static void appendWithStyle(String src, int from, int to, java.util.ArrayDeque<String> open,
			Map<String, Style> styles, StringBuilder plain, List<Style> styleList) {
		if (to <= from || src == null) return;
		Style st = Style.EMPTY;
		if (!open.isEmpty() && styles != null) {
			Style found = styles.get(open.peek());
			if (found != null) st = found;
		}
		for (int i = from; i < to; i++) {
			plain.append(src.charAt(i));
			styleList.add(st);
		}
	}

	/** Собрать одну строку из стилевой разметки перевода. */
	public static Component decodeMarkupLine(String markup, Map<String, Style> styles, Map<String, String> icons,
			boolean stripHover, Component hoverOriginal) {
		Decoded d = decodeMarkup(markup, styles, icons);
		return componentOf(d.plain(), d.styles(), 0, d.plain().length(), stripHover, hoverOriginal);
	}

	/** Собрать строки абзаца из стилевой разметки перевода, разбив текст на исходное число строк. */
	public static List<Component> decodeMarkupParagraph(String markup, Map<String, Style> styles, Map<String, String> icons,
			List<Component> originals, boolean stripHover, Component hoverOriginal) {
		List<Component> out = new ArrayList<>();
		Decoded d = decodeMarkup(markup, styles, icons);
		List<String> origLines = new ArrayList<>();
		for (Component c : originals) origLines.add(c == null ? "" : TextNormalizer.clean(c.getString()));
		for (int[] r : splitRanges(d.plain(), origLines)) {
			out.add(componentOf(d.plain(), d.styles(), r[0], r[1], stripHover, hoverOriginal));
		}
		return out;
	}

	/**
	 * Пересобрать компонент с переводом, сохранив форматирование.
	 * @param stripHover убрать исходные hover-события (для чата: оригинал показываем только по Alt)
	 * @param hoverOriginal если не null — навесить hover с оригиналом (Alt зажат)
	 */
	public static Component rebuild(Component original, String translated, boolean stripHover, Component hoverOriginal) {
		if (original == null) return Component.literal(translated == null ? "" : translated);
		if (translated == null || translated.isEmpty()) return original;
		// На случай, если модель вернула §-коды — убираем; форматирование берём из оригинала.
		String tr = TextNormalizer.stripFormatting(translated);
		if (tr.isBlank()) return original;
		List<Run> runs = flatten(original);
		if (runs.isEmpty()) return Component.literal(tr).withStyle(sanitize(Style.EMPTY, stripHover, hoverOriginal));

		String plain = concat(runs);
		if (plain.isEmpty()) return original;

		int lead = 0;
		while (lead < plain.length() && isDecoAt(plain, lead)) lead++;
		int trail = plain.length();
		while (trail > lead && isDecoChar(plain.charAt(trail - 1))) trail--;
		if (lead >= trail) {
			// Строка только из декора (▬▬▬▬, звёзды, разделители) — не переводим и не ломаем.
			return styled(runs, stripHover, hoverOriginal);
		}

		int tLead = 0;
		while (tLead < tr.length() && isDecoAt(tr, tLead)) tLead++;
		int tTrail = tr.length();
		while (tTrail > tLead && isDecoChar(tr.charAt(tTrail - 1))) tTrail--;
		if (tLead >= tTrail) return styled(runs, stripHover, hoverOriginal);

		String origCore = plain.substring(lead, trail);
		String transCore = tr.substring(tLead, tTrail).trim();
		if (transCore.isEmpty()) return styled(runs, stripHover, hoverOriginal);

		transCore = restoreInteriorIcons(origCore, transCore);

		Style[] origStyles = stylesOf(runs, plain.length());
		Style[] mapped = mapCoreStyles(origCore, origStyles, lead, plain, transCore);

		MutableComponent out = Component.empty();
		appendRange(out, runs, 0, lead, stripHover, hoverOriginal);
		for (Run r : runsFromStyles(transCore, mapped)) {
			out.append(styledLiteral(r.text(), r.style(), stripHover, hoverOriginal));
		}
		appendRange(out, runs, trail, plain.length(), stripHover, hoverOriginal);
		return out;
	}

	/**
	 * Пересобрать абзац из нескольких строк как единое целое: цвета, якоря и потерянные иконки
	 * считаются по всему тексту абзаца, и только потом текст режется на строки.
	 */
	public static List<Component> rebuildParagraph(List<Component> originals, String translated,
			boolean stripHover, Component hoverOriginal) {
		List<Component> out = new ArrayList<>();
		if (originals == null || originals.isEmpty()) return out;
		if (originals.size() == 1) {
			out.add(rebuild(originals.get(0), translated, stripHover, hoverOriginal));
			return out;
		}
		String tr = TextNormalizer.stripFormatting(translated == null ? "" : translated);
		if (tr.isBlank()) { out.addAll(originals); return out; }
		List<Run> runs = new ArrayList<>();
		List<String> origLines = new ArrayList<>();
		for (int i = 0; i < originals.size(); i++) {
			Component c = originals.get(i);
			origLines.add(c == null ? "" : c.getString());
			if (i > 0) {
				Style nl = runs.isEmpty() ? Style.EMPTY : runs.get(runs.size() - 1).style();
				runs.add(new Run("\n", nl));
			}
			if (c != null) runs.addAll(flatten(c));
		}
		String origFull = concat(runs);
		if (origFull.isEmpty()) { out.addAll(originals); return out; }
		tr = restoreInteriorIcons(origFull, tr);
		Style[] styles = mapCoreStyles(origFull, stylesOf(runs, origFull.length()), 0, origFull, tr);
		for (int[] r : splitRanges(tr, origLines)) {
			out.add(componentOf(tr, styles, r[0], r[1], stripHover, hoverOriginal));
		}
		return out;
	}

	/** Диапазоны строк перевода: по переносам модели, иначе пропорционально словам оригинала. */
	private static int[][] splitRanges(String tr, List<String> origLines) {
		int n = origLines.size();
		int[][] res = new int[n][2];
		String[] raw = tr.split("\\R", -1);
		boolean sameCount = raw.length == n;
		if (sameCount) for (String s : raw) if (s.trim().isEmpty()) { sameCount = false; break; }
		if (sameCount) {
			int pos = 0;
			for (int i = 0; i < n; i++) {
				res[i][0] = pos;
				res[i][1] = pos + raw[i].length();
				pos += raw[i].length() + 1;
			}
			return res;
		}
		List<int[]> words = wordSpans(tr, 0, tr.length());
		int W = words.size();
		if (W == 0) return res;
		int[] w = new int[n];
		int total = 0;
		for (int i = 0; i < n; i++) {
			String line = origLines.get(i) == null ? "" : origLines.get(i).trim();
			w[i] = Math.max(1, line.isEmpty() ? 1 : line.split("\\s+").length);
			total += w[i];
		}
		int pos = 0, cum = 0;
		for (int i = 0; i < n; i++) {
			cum += w[i];
			int target = i == n - 1 ? W : (int) Math.round(W * (cum / (double) total));
			target = Math.max(pos, Math.min(W, target));
			if (i < n - 1 && W - pos >= n - i) target = Math.max(target, pos + 1);
			res[i][0] = pos < W ? words.get(pos)[0] : tr.length();
			res[i][1] = target > pos ? words.get(target - 1)[1] : res[i][0];
			pos = target;
		}
		return res;
	}

	private static Component componentOf(String text, Style[] styles, int from, int to,
			boolean stripHover, Component hoverOriginal) {
		MutableComponent out = Component.empty();
		int a = Math.max(0, Math.min(from, text.length()));
		int b = Math.max(a, Math.min(to, text.length()));
		String sub = text.substring(a, b);
		for (Run r : runsFromStyles(sub, slice(styles, a, b))) {
			out.append(styledLiteral(r.text(), r.style(), stripHover, hoverOriginal));
		}
		return out;
	}

	private static Style[] slice(Style[] styles, int from, int to) {
		Style[] out = new Style[Math.max(0, to - from)];
		for (int i = 0; i < out.length; i++) out[i] = styleAt(styles, from + i);
		return out;
	}

	private static MutableComponent styled(List<Run> runs, boolean stripHover, Component hoverOriginal) {
		MutableComponent out = Component.empty();
		for (Run r : runs) {
			if (r.text().isEmpty()) continue;
			out.append(styledLiteral(r.text(), r.style(), stripHover, hoverOriginal));
		}
		return out;
	}

	private static String concat(List<Run> runs) {
		StringBuilder b = new StringBuilder();
		for (Run r : runs) b.append(r.text());
		return b.toString();
	}

	private static Style[] stylesOf(List<Run> runs, int length) {
		Style[] arr = new Style[length];
		int pos = 0;
		for (Run r : runs) {
			for (int k = 0; k < r.text().length() && pos < length; k++) arr[pos++] = r.style() == null ? Style.EMPTY : r.style();
		}
		while (pos < length) arr[pos++] = Style.EMPTY;
		return arr;
	}

	private static void appendRange(MutableComponent out, List<Run> runs, int from, int to, boolean stripHover, Component hoverOriginal) {
		int pos = 0;
		for (Run r : runs) {
			int s = pos, e = pos + r.text().length();
			pos = e;
			if (e <= from || s >= to) continue;
			int a = Math.max(from, s), b = Math.min(to, e);
			if (b <= a) continue;
			String sub = r.text().substring(a - s, b - s);
			if (!sub.isEmpty()) out.append(styledLiteral(sub, r.style(), stripHover, hoverOriginal));
		}
	}

	private static List<Run> runsFromStyles(String text, Style[] styles) {
		List<Run> out = new ArrayList<>();
		if (text == null || text.isEmpty()) return out;
		int start = 0;
		Style cur = styleAt(styles, 0);
		for (int i = 1; i < text.length(); i++) {
			Style st = styleAt(styles, i);
			if (!st.equals(cur)) {
				out.add(new Run(text.substring(start, i), cur));
				start = i;
				cur = st;
			}
		}
		out.add(new Run(text.substring(start), cur));
		return out;
	}

	private static Style styleAt(Style[] styles, int i) {
		if (styles == null || styles.length == 0) return Style.EMPTY;
		int k = Math.max(0, Math.min(styles.length - 1, i));
		return styles[k] == null ? Style.EMPTY : styles[k];
	}

	// ------------------------------------------------------------------ icons / decoration

	/** Иконка/кастомный глиф SkyBlock (символы, PUA, стрелки, звёзды, сердца, значки). */
	public static boolean isIcon(int cp) {
		if (cp >= 0xE000 && cp <= 0xF8FF) return true;
		if (cp >= 0xF0000 && cp <= 0xFFFFD) return true;
		if (cp == 0x2E15 || cp == 0x2022 || cp == 0x2027 || cp == 0x00B7) return true; // ⸕ • ‧ ·
		if (cp <= 0x7F) return false; // ASCII +, -, =, <, > — не иконки, а часть чисел/текста
		int type = Character.getType(cp);
		return type == Character.OTHER_SYMBOL || type == Character.MATH_SYMBOL || type == Character.MODIFIER_SYMBOL;
	}

	/** Символ, который считается декором на краю строки: иконка, пробел или пунктуация (не буква/цифра). */
	private static boolean isDecoChar(char c) {
		return !Character.isLetterOrDigit(c);
	}

	/** Как isDecoChar, но знак + или - перед цифрой — часть числа (+50, -3), а не декор края. */
	private static boolean isDecoAt(String s, int i) {
		char c = s.charAt(i);
		if ((c == '+' || c == '-') && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1))) return false;
		return isDecoChar(c);
	}

	// ------------------------------------------------------------------ interior icons

	/**
	 * Иконки переносим по смыслу: убираем иконки перевода и ставим каждую иконку оригинала
	 * рядом с переведённым соседним словом (учитывая лексические соответствия), чтобы модель
	 * не могла потерять, продублировать или переставить иконку.
	 */
	private static String restoreInteriorIcons(String origCore, String transCore) {
		try {
			List<Tok> ots = tokenize(origCore);
			List<Tok> origIcons = new ArrayList<>();
			Set<String> glyphs = new LinkedHashSet<>();
			for (Tok t : ots) if (t.kind == K_ICON) { origIcons.add(t); glyphs.add(t.key); }
			if (origIcons.isEmpty()) return transCore;

			StringBuilder clean = new StringBuilder();
			int cpos = 0;
			Map<String, List<Integer>> existing = new LinkedHashMap<>();
			for (Tok t : tokenize(transCore)) {
				if (t.kind == K_ICON && glyphs.contains(t.key)) {
					clean.append(transCore, cpos, t.start);
					existing.computeIfAbsent(t.key, k -> new ArrayList<>()).add(clean.length());
					cpos = t.end;
					// если иконка стояла между пробелами, убираем один пробел, чтобы не оставалось двойного
					if (t.start > 0 && Character.isWhitespace(transCore.charAt(t.start - 1))
							&& cpos < transCore.length() && Character.isWhitespace(transCore.charAt(cpos))) {
						cpos++;
					}
				}
			}
			clean.append(transCore, cpos, transCore.length());
			String base = clean.toString();
			List<Tok> baseToks = tokenize(base);

			Map<Integer, int[]> mapped = new LinkedHashMap<>();
			Map<String, Integer> used = new LinkedHashMap<>();
			for (int i = 0; i < ots.size(); i++) {
				Tok o = ots.get(i);
				if (o.kind == K_ICON) continue;
				int[] m = matchNth(o, base, baseToks, used);
				if (m != null) mapped.put(i, m);
			}

			record Ins(int offset, String glyph, boolean gapBefore, boolean gapAfter) {}
			List<Ins> ins = new ArrayList<>();
			Map<String, Integer> existingUse = new LinkedHashMap<>();
			for (int idx = 0; idx < ots.size(); idx++) {
				Tok icon = ots.get(idx);
				if (icon.kind != K_ICON) continue;
				int prevMapped = -1, prevDist = Integer.MAX_VALUE;
				for (int i = idx - 1; i >= 0; i--) {
					if (ots.get(i).kind != K_ICON && mapped.containsKey(i)) { prevMapped = i; prevDist = idx - i; break; }
				}
				int nextMapped = -1, nextDist = Integer.MAX_VALUE;
				for (int i = idx + 1; i < ots.size(); i++) {
					if (ots.get(i).kind != K_ICON && mapped.containsKey(i)) { nextMapped = i; nextDist = i - idx; break; }
				}
				int offset;
				if (prevMapped >= 0 && prevDist <= 4 && (nextMapped < 0 || nextDist > 4 || prevDist <= nextDist)) {
					offset = mapped.get(prevMapped)[1];
				} else if (nextMapped >= 0 && nextDist <= 4) {
					offset = mapped.get(nextMapped)[0];
				} else {
					List<Integer> ex = existing.getOrDefault(icon.key, List.of());
					int ei = existingUse.getOrDefault(icon.key, 0);
					if (ei < ex.size()) { offset = ex.get(ei); existingUse.put(icon.key, ei + 1); }
					else if (prevMapped >= 0 && (nextMapped < 0 || prevDist <= nextDist)) offset = mapped.get(prevMapped)[1];
					else if (nextMapped >= 0) offset = mapped.get(nextMapped)[0];
					else offset = base.length();
				}
				int prevEnd = prevNonIconEnd(ots, idx);
				int nextStart = nextNonIconStart(ots, idx);
				boolean gapBefore = prevEnd < 0 || whitespaceBetween(origCore, prevEnd, icon.start);
				boolean gapAfter = nextStart < 0 || whitespaceBetween(origCore, icon.end, nextStart);
				ins.add(new Ins(offset, icon.key, gapBefore, gapAfter));
			}
			ins.sort(Comparator.comparingInt(Ins::offset));
			StringBuilder out = new StringBuilder();
			int pos = 0;
			for (Ins in : ins) {
				int off = Math.max(pos, Math.min(base.length(), in.offset()));
				out.append(base, pos, off);
				pos = off;
				boolean spBefore = in.gapBefore() && off > 0 && !Character.isWhitespace(base.charAt(off - 1));
				boolean spAfter = in.gapAfter() && off < base.length() && !Character.isWhitespace(base.charAt(off));
				if (spBefore) out.append(' ');
				out.append(in.glyph());
				if (spAfter) out.append(' ');
			}
			out.append(base, pos, base.length());
			return out.toString();
		} catch (Throwable t) {
			return transCore;
		}
	}

	private static int prevNonIconEnd(List<Tok> ots, int iconIdx) {
		List<Tok> o = ots;
		for (int i = iconIdx - 1; i >= 0; i--) if (ots.get(i).kind != K_ICON) return ots.get(i).end;
		return -1;
	}

	private static int nextNonIconStart(List<Tok> ots, int iconIdx) {
		for (int i = iconIdx + 1; i < ots.size(); i++) if (ots.get(i).kind != K_ICON) return ots.get(i).start;
		return -1;
	}

	private static boolean whitespaceBetween(String s, int from, int to) {
		for (int i = Math.max(0, from); i < Math.min(s.length(), to); i++) {
			if (Character.isWhitespace(s.charAt(i))) return true;
		}
		return false;
	}

	private static int[] matchNth(Tok o, String base, List<Tok> baseToks, Map<String, Integer> used) {
		List<int[]> occ = new ArrayList<>();
		String sig;
		if (o.kind == K_LATIN && LEXICAL.containsKey(o.key)) {
			Set<String> ru = LEXICAL.get(o.key);
			Matcher m = CYR_WORD.matcher(base);
			while (m.find()) {
				if (ru.contains(m.group().toLowerCase(java.util.Locale.ROOT))) occ.add(new int[]{m.start(), m.end()});
			}
			sig = "L:" + o.key;
		} else {
			for (Tok t : baseToks) if (t.kind == o.kind && keyMatch(o, t)) occ.add(new int[]{t.start, t.end});
			sig = "T:" + o.kind + ":" + o.key;
		}
		if (occ.isEmpty()) return null;
		int n = used.getOrDefault(sig, 0);
		used.put(sig, n + 1);
		return occ.get(Math.min(n, occ.size() - 1));
	}

	private static int findTokenEnd(List<Tok> list, Tok needle) {
		for (Tok t : list) if (t.kind == needle.kind && keyMatch(needle, t)) return t.end;
		return -1;
	}

	private static int findTokenStart(List<Tok> list, Tok needle) {
		for (Tok t : list) if (t.kind == needle.kind && keyMatch(needle, t)) return t.start;
		return -1;
	}

	// ------------------------------------------------------------------ anchors

	private static final int K_NUM = 1, K_ICON = 2, K_LATIN = 3;

	private static final class Tok {
		final String key;
		final String raw;
		final int kind, start, end;

		Tok(String key, String raw, int kind, int start, int end) {
			this.key = key;
			this.raw = raw;
			this.kind = kind;
			this.start = start;
			this.end = end;
		}
	}

	private static List<Tok> tokenize(String s) {
		List<Tok> out = new ArrayList<>();
		int i = 0, len = s.length();
		while (i < len) {
			int cp = s.codePointAt(i);
			if (isIcon(cp)) {
				int j = i;
				while (j < len) {
					int c2 = s.codePointAt(j);
					if (!isIcon(c2)) break;
					j += Character.charCount(c2);
				}
				String raw = s.substring(i, j);
				out.add(new Tok(raw, raw, K_ICON, i, j));
				i = j;
				continue;
			}
			char c = s.charAt(i);
			if (Character.isDigit(c) || ((c == '+' || c == '-') && i + 1 < len && Character.isDigit(s.charAt(i + 1)))) {
				Matcher m = NUM.matcher(s);
				m.region(i, len);
				if (m.lookingAt()) {
					String raw = m.group();
					out.add(new Tok(normNum(raw), raw, K_NUM, i, m.end()));
					i = m.end();
					continue;
				}
			}
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
				Matcher m = LATIN.matcher(s);
				m.region(i, len);
				if (m.lookingAt()) {
					String raw = m.group();
					if (raw.length() >= 2 || (raw.length() == 1 && ROMAN.indexOf(Character.toUpperCase(raw.charAt(0))) >= 0)) {
						out.add(new Tok(raw.toLowerCase(java.util.Locale.ROOT), raw, K_LATIN, i, m.end()));
						i = m.end();
						continue;
					}
				}
			}
			i += Character.charCount(cp);
		}
		return out;
	}

	private static String normNum(String raw) {
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < raw.length(); i++) {
			char c = raw.charAt(i);
			if (c == ',' || Character.isWhitespace(c) || c == '+') continue;
			b.append(Character.toLowerCase(c));
		}
		return b.toString();
	}

	private static boolean keyMatch(Tok a, Tok b) {
		if (a.kind != b.kind) return false;
		return a.key.equals(b.key);
	}

	private record Anchor(int oStart, int oEnd, int tStart, int tEnd, int weight) {}

	// Служебные слова и частые игровые термины: помогают не «съезжать» цветам, когда порядок/число слов
	// в переводе отличается от английского (Held Item: → Предмет в руке:, against → против, and → и).
	private static final Map<String, Set<String>> LEXICAL = lexicalMap();

	private static Map<String, Set<String>> lexicalMap() {
		Map<String, Set<String>> m = new LinkedHashMap<>();
		addLex(m, "and", "и", "а");
		addLex(m, "or", "или", "либо");
		addLex(m, "against", "против", "напротив");
		addLex(m, "from", "от", "из");
		addLex(m, "with", "с", "со");
		addLex(m, "while", "при", "пока", "когда");
		addLex(m, "in", "в", "во");
		addLex(m, "on", "на");
		addLex(m, "not", "не");
		addLex(m, "for", "для", "за");
		addLex(m, "you", "ты", "вы", "тебя", "вас", "тебе", "вам");
		addLex(m, "your", "твой", "твоя", "твоё", "твои", "твоего", "твоей", "ваши", "ваш", "ваша", "ваше");
		addLex(m, "this", "этот", "эта", "это", "эти");
		addLex(m, "grants", "даёт", "дает", "дают");
		addLex(m, "grant", "даёт", "дает", "дать");
		addLex(m, "gain", "получай", "получи", "получает", "получать", "даёт", "дает");
		addLex(m, "gains", "получает", "получают");
		addLex(m, "costs", "тратит", "стоит", "требуют");
		addLex(m, "cost", "стоимость", "цена", "тратит");
		addLex(m, "deal", "наносит", "наноси", "наносить", "нанести");
		addLex(m, "deals", "наносит", "наносят");
		addLex(m, "reduces", "снижает", "уменьшает", "сокращает");
		addLex(m, "reduce", "снижает", "уменьшает", "сокращать");
		addLex(m, "increases", "увеличивает", "повышает", "усиливает");
		addLex(m, "increase", "увеличивает", "повышает");
		addLex(m, "multiply", "умножает", "умножь", "умножить");
		addLex(m, "multiplies", "умножает");
		addLex(m, "damage", "урон", "урона", "урону", "уроном");
		addLex(m, "defense", "защита", "защиты", "защиту", "защитой", "защите");
		addLex(m, "health", "здоровье", "здоровья", "здоровью", "здоровьем");
		addLex(m, "strength", "сила", "силы", "силу", "силой", "силе");
		addLex(m, "speed", "скорость", "скорости", "скоростью");
		addLex(m, "intelligence", "интеллект", "интеллекта", "интеллекту", "интеллектом");
		addLex(m, "ferocity", "свирепость", "свирепости", "свирепостью");
		addLex(m, "mana", "мана", "маны", "ману", "маной");
		addLex(m, "soulflow", "эфир", "эфира", "эфиру", "эфиром");
		addLex(m, "cooldown", "перезарядка", "перезарядки", "перезарядку", "перезарядкой");
		addLex(m, "ability", "способность", "способности", "способностью");
		addLex(m, "bonus", "бонус", "бонуса", "бонусу", "бонусом", "бонусы");
		addLex(m, "pet", "питомец", "питомца", "питомцу", "питомцем", "питомцы");
		addLex(m, "item", "предмет", "предмета", "предмету", "предметом", "предметы");
		addLex(m, "level", "уровень", "уровня", "уровню", "уровнем", "уровни");
		addLex(m, "chance", "шанс", "шанса", "шансом");
		addLex(m, "gemstone", "самоцвет", "самоцвета", "самоцвету", "самоцветом", "самоцвете",
				"самоцветы", "самоцветов", "самоцветам", "самоцветами", "самоцветах");
		addLex(m, "gemstones", "самоцветы", "самоцветов", "самоцветам", "самоцветами", "самоцветах", "самоцвета");
		addLex(m, "jungle", "джунгли", "джунглей", "джунглям", "джунглями", "джунглях", "джунгле");
		addLex(m, "jungles", "джунгли", "джунглей", "джунглям", "джунглями", "джунглях");
		addLex(m, "island", "остров", "острова", "острову", "островом", "острове", "островов", "островам", "островами", "островах");
		addLex(m, "islands", "острова", "островов", "островам", "островами", "островах");
		addLex(m, "mob", "моб", "моба", "мобу", "мобом", "мобе", "мобы", "мобов", "мобам", "мобами", "мобах");
		addLex(m, "mobs", "мобы", "мобов", "мобам", "мобами", "мобах", "моба");
		addLex(m, "undead", "нежить", "нежити", "нежитью", "нежитям", "нежитями", "нежитях");
		String[] forest = {"лесной", "лесная", "лесное", "лесные", "лесного", "лесному", "лесным", "лесными", "лесных", "лесном"};
		addLex(m, "woodland", forest);
		addLex(m, "forest", forest);
		addLex(m, "shard", "осколок", "осколка", "осколку", "осколком", "осколке",
				"осколки", "осколков", "осколкам", "осколками", "осколках");
		addLex(m, "shards", "осколки", "осколков", "осколкам", "осколками", "осколках", "осколка");
		return m;
	}

	private static void addLex(Map<String, Set<String>> m, String en, String... ru) {
		m.put(en, Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(ru))));
	}

	private static final java.util.regex.Pattern LATIN_WORD = java.util.regex.Pattern.compile("[A-Za-z]+");
	private static final java.util.regex.Pattern CYR_WORD = java.util.regex.Pattern.compile("[\\p{IsCyrillic}]+");

	/** Цветной термин категории («Woodland mobs», «Forest shards») красит и следующее существительное. */
	private static void extendCategoryColor(String origCore, Style[] origStyles, int origOffset) {
		try {
			Set<String> heads = Set.of("mob", "mobs", "creature", "creatures");
			List<int[]> ws = wordSpans(origCore, 0, origCore.length());
			for (int i = 1; i < ws.size(); i++) {
				String word = origCore.substring(ws.get(i)[0], ws.get(i)[1]).toLowerCase(java.util.Locale.ROOT)
						.replaceAll("[^a-z]", "");
				if (!heads.contains(word)) continue;
				Style prev = wordStyle(origStyles, origCore, ws.get(i - 1)[0], ws.get(i - 1)[1]);
				Style cur = wordStyle(origStyles, origCore, ws.get(i)[0], ws.get(i)[1]);
				if (prev != null && prev.getColor() != null && cur != null && cur.getColor() != null
						&& !prev.equals(cur)) {
					for (int k = ws.get(i)[0]; k < ws.get(i)[1]; k++) origStyles[origOffset + k] = prev;
				}
			}
		} catch (Throwable ignored) { }
	}

	private static Style[] mapCoreStyles(String origCore, Style[] origStyles, int origOffset, String origFull, String transCore) {
		extendCategoryColor(origCore, origStyles, origOffset);
		Style[] result = new Style[transCore.length()];
		List<Tok> ot = tokenize(origCore);
		List<Tok> tt = tokenize(transCore);
		List<Anchor> anchors = new ArrayList<>();
		// 1) Числа, латинские имена, иконки — сильные смысловые якоря.
		int cursor = 0;
		for (Tok o : ot) {
			for (int j = cursor; j < tt.size(); j++) {
				Tok t = tt.get(j);
				if (keyMatch(o, t)) {
					int w = o.kind == K_ICON ? 80 : (o.kind == K_NUM ? 70 : 60);
					anchors.add(new Anchor(o.start, o.end, t.start, t.end, w));
					cursor = j + 1;
					break;
				}
			}
		}
		// 2) Клавиши (RIGHT CLICK → ПКМ): вес выше, чем у двух латинских токенов.
		anchors.addAll(keybindAnchors(origCore, transCore));
		// 3) Служебные слова/термины.
		anchors.addAll(lexicalAnchors(origCore, transCore));
		// 4) Пунктуация: двоеточия, скобки, тире, запятые — границы цветовых блоков.
		anchors.addAll(punctuationAnchors(origCore, transCore, ot, tt));
		anchors = selectAnchors(anchors);
		if (anchors.isEmpty()) {
			fillGapSmart(origStyles, origFull, origOffset, origOffset + origCore.length(), result, transCore, 0, transCore.length());
		} else {
			int oPos = 0, tPos = 0;
			for (Anchor a : anchors) {
				fillGapSmart(origStyles, origFull, origOffset + oPos, origOffset + a.oStart, result, transCore, tPos, a.tStart);
				fillAnchor(origStyles, origOffset + a.oStart, origOffset + a.oEnd, result, a.tStart, a.tEnd);
				oPos = a.oEnd;
				tPos = a.tEnd;
			}
			fillGapSmart(origStyles, origFull, origOffset + oPos, origOffset + origCore.length(), result, transCore, tPos, transCore.length());
		}
		for (int i = 0; i < result.length; i++) if (result[i] == null) result[i] = styleAt(origStyles, origOffset);
		applyPunctuationColors(origCore, origStyles, origOffset, transCore, result);
		return result;
	}

	/** Знаки препинания (запятые/точки) красим стилем такого же знака оригинала в том же порядке. */
	private static void applyPunctuationColors(String origCore, Style[] origStyles, int origOffset,
			String transCore, Style[] result) {
		if (origCore == null || transCore == null || result == null) return;
		Style base = styleAt(origStyles, origOffset);
		for (char ch : new char[]{',', '.', ';'}) {
			List<Integer> op = new ArrayList<>();
			for (int i = 0; i < origCore.length(); i++) {
				if (origCore.charAt(i) == ch && isStandalonePunct(origCore, i)) op.add(i);
			}
			List<Integer> tp = new ArrayList<>();
			for (int i = 0; i < transCore.length(); i++) {
				if (transCore.charAt(i) == ch && isStandalonePunct(transCore, i)) tp.add(i);
			}
			if (tp.isEmpty()) continue;
			if (op.isEmpty()) {
				for (int i : tp) if (i < result.length) result[i] = base;
				continue;
			}
			int T = tp.size(), O = op.size();
			if (T == O) {
				for (int k = 0; k < T; k++) result[tp.get(k)] = styleAt(origStyles, origOffset + op.get(k));
				continue;
			}
			// Монотонное сопоставление: порядок знаков в переводе сохраняется.
			double[][] dp = new double[T + 1][O + 1];
			int[][] prev = new int[T + 1][O + 1];
			for (double[] row : dp) Arrays.fill(row, Double.MAX_VALUE);
			for (int o = 0; o < O; o++) dp[0][o] = 0;
			for (int t = 1; t <= T; t++) {
				for (int o = 0; o < O; o++) {
					double best = Double.MAX_VALUE;
					int bi = -1;
					for (int p = 0; p <= o; p++) {
						if (dp[t - 1][p] >= Double.MAX_VALUE) continue;
						double cost = dp[t - 1][p] + Math.abs(
								tp.get(t - 1) / (double) Math.max(1, transCore.length())
								- op.get(o) / (double) Math.max(1, origCore.length()));
						if (cost < best) { best = cost; bi = p; }
					}
					dp[t][o] = best;
					prev[t][o] = bi;
				}
			}
			int bestO = 0;
			for (int o = 1; o < O; o++) if (dp[T][o] < dp[T][bestO]) bestO = o;
			int[] map = new int[T];
			int o = bestO;
			for (int t = T; t >= 1; t--) {
				map[t - 1] = op.get(o);
				o = prev[t][o];
				if (o < 0) o = 0;
			}
			for (int k = 0; k < T; k++) result[tp.get(k)] = styleAt(origStyles, origOffset + map[k]);
		}
	}

	private static boolean isStandalonePunct(String s, int i) {
		char c = s.charAt(i);
		char prev = i > 0 ? s.charAt(i - 1) : ' ';
		char next = i + 1 < s.length() ? s.charAt(i + 1) : ' ';
		if (Character.isDigit(prev) && Character.isDigit(next)) return false; // 1.5, 1,000
		if (c == '.' && Character.isLetterOrDigit(prev) && Character.isLetterOrDigit(next)) return false; // e.g.
		return true;
	}

	/** Выбрать непересекающуюся монотонную цепочку якорей с максимальным суммарным весом. */
	private static List<Anchor> selectAnchors(List<Anchor> candidates) {
		List<Anchor> list = new ArrayList<>();
		for (Anchor a : candidates) {
			if (a.oEnd <= a.oStart || a.tEnd <= a.tStart) continue;
			list.add(a);
		}
		list.sort(Comparator.comparingInt((Anchor a) -> a.oStart).thenComparingInt(a -> a.oEnd)
				.thenComparingInt(a -> a.tStart).thenComparingInt(a -> a.tEnd));
		int n = list.size();
		if (n == 0) return List.of();
		int[] dp = new int[n];
		int[] prev = new int[n];
		int best = -1;
		for (int i = 0; i < n; i++) {
			Anchor ai = list.get(i);
			dp[i] = ai.weight;
			prev[i] = -1;
			for (int j = 0; j < i; j++) {
				Anchor aj = list.get(j);
				if (aj.oEnd <= ai.oStart && aj.tEnd <= ai.tStart && dp[j] + ai.weight > dp[i]) {
					dp[i] = dp[j] + ai.weight;
					prev[i] = j;
				}
			}
			if (best < 0 || dp[i] > dp[best]) best = i;
		}
		List<Anchor> out = new ArrayList<>();
		for (int i = best; i >= 0; i = prev[i]) out.add(list.get(i));
		Collections.reverse(out);
		return out;
	}

	private static List<Anchor> keybindAnchors(String origCore, String transCore) {
		List<Anchor> out = new ArrayList<>();
		List<int[]> o = new ArrayList<>();
		List<int[]> t = new ArrayList<>();
		Matcher mo = KEY_ORIG.matcher(origCore);
		while (mo.find()) o.add(new int[]{mo.start(), mo.end()});
		Matcher mt = KEY_TRANS.matcher(transCore);
		while (mt.find()) t.add(new int[]{mt.start(), mt.end()});
		int n = Math.min(o.size(), t.size());
		for (int i = 0; i < n; i++) {
			out.add(new Anchor(o.get(i)[0], o.get(i)[1], t.get(i)[0], t.get(i)[1], 150));
		}
		return out;
	}

	private static List<Anchor> lexicalAnchors(String origCore, String transCore) {
		List<Anchor> out = new ArrayList<>();
		List<int[]> ow = new ArrayList<>();
		List<String> owText = new ArrayList<>();
		Matcher mo = LATIN_WORD.matcher(origCore);
		while (mo.find()) {
			String low = mo.group().toLowerCase(java.util.Locale.ROOT);
			if (LEXICAL.containsKey(low)) {
				ow.add(new int[]{mo.start(), mo.end()});
				owText.add(low);
			}
		}
		if (ow.isEmpty()) return out;
		List<int[]> tw = new ArrayList<>();
		List<String> twText = new ArrayList<>();
		Matcher mt = CYR_WORD.matcher(transCore);
		while (mt.find()) {
			tw.add(new int[]{mt.start(), mt.end()});
			twText.add(mt.group().toLowerCase(java.util.Locale.ROOT));
		}
		if (tw.isEmpty()) return out;
		double oLen = Math.max(1, origCore.length()), tLen = Math.max(1, transCore.length());
		for (int i = 0; i < ow.size(); i++) {
			Set<String> ru = LEXICAL.get(owText.get(i));
			if (ru == null) continue;
			double of = (ow.get(i)[0] + ow.get(i)[1]) / 2.0 / oLen;
			for (int j = 0; j < tw.size(); j++) {
				if (!ru.contains(twText.get(j))) continue;
				double tf = (tw.get(j)[0] + tw.get(j)[1]) / 2.0 / tLen;
				int bonus = Math.max(0, 6 - (int) Math.round(Math.abs(of - tf) * 12));
				out.add(new Anchor(ow.get(i)[0], ow.get(i)[1], tw.get(j)[0], tw.get(j)[1], 35 + bonus));
			}
		}
		return out;
	}

	private static List<Anchor> punctuationAnchors(String origCore, String transCore, List<Tok> ot, List<Tok> tt) {
		List<Anchor> out = new ArrayList<>();
		String punct = ":[]()—–|;,";
		double oLen = Math.max(1, origCore.length()), tLen = Math.max(1, transCore.length());
		for (int ci = 0; ci < punct.length(); ci++) {
			char ch = punct.charAt(ci);
			int base = switch (ch) {
				case ':', '[', ']' -> 24;
				case '(', ')' -> 18;
				case '—', '–', '|', ';' -> 12;
				default -> 7; // запятая
			};
			List<Integer> op = new ArrayList<>(), tp = new ArrayList<>();
			for (int i = 0; i < origCore.length(); i++) if (origCore.charAt(i) == ch && !insideToken(ot, i)) op.add(i);
			for (int i = 0; i < transCore.length(); i++) if (transCore.charAt(i) == ch && !insideToken(tt, i)) tp.add(i);
			for (int oi : op) {
				for (int ti : tp) {
					double of = oi / oLen, tf = ti / tLen;
					int bonus = Math.max(0, 4 - (int) Math.round(Math.abs(of - tf) * 10));
					out.add(new Anchor(oi, oi + 1, ti, ti + 1, base + bonus));
				}
			}
		}
		return out;
	}

	private static boolean insideToken(List<Tok> toks, int pos) {
		for (Tok t : toks) if (pos >= t.start && pos < t.end) return true;
		return false;
	}

	/**
	 * Заливка промежутка между якорями. Один стиль — просто он; градиент — по символам;
	 * иначе — по смысловым цветовым блокам (целыми словами перевода, без разрезания слова).
	 */
	private static void fillGapSmart(Style[] origStyles, String origFull, int oStart, int oEnd, Style[] result, String transText, int tStart, int tEnd) {
		if (tEnd <= tStart) return;
		if (oEnd <= oStart) {
			int p = oStart;
			while (origFull != null && p < origFull.length() && Character.isWhitespace(origFull.charAt(p))) p++;
			Style s = (origFull != null && p < origFull.length())
					? styleAt(origStyles, p) : styleAt(origStyles, Math.max(0, oStart - 1));
			for (int k = tStart; k < tEnd; k++) result[k] = s;
			return;
		}
		if (!hasStyleChange(origStyles, oStart, oEnd)) {
			Style s = styleAt(origStyles, oStart);
			for (int k = tStart; k < tEnd; k++) result[k] = s;
			return;
		}
		if (isGradient(origStyles, oStart, oEnd)) {
			fillGap(origStyles, oStart, oEnd, result, tStart, tEnd);
			return;
		}
		fillGapByRuns(origStyles, origFull, oStart, oEnd, result, transText, tStart, tEnd);
	}

	private static boolean hasStyleChange(Style[] styles, int from, int to) {
		if (to - from <= 1) return false;
		Style first = styleAt(styles, from);
		for (int i = from + 1; i < to; i++) if (!styleAt(styles, i).equals(first)) return true;
		return false;
	}

	private static boolean isGradient(Style[] styles, int from, int to) {
		int changes = 0;
		Style prev = styleAt(styles, from);
		for (int i = from + 1; i < to; i++) {
			Style cur = styleAt(styles, i);
			if (!cur.equals(prev)) { changes++; prev = cur; }
		}
		// Градиент — это смена цвета почти на каждом символе (радужные Dyes/sparkle),
		// а не несколько обычных цветовых блоков в длинном абзаце.
		return changes >= 3 && (to - from) <= (changes + 1) * 2.4;
	}

	private record RunSeg(Style style, int firstWord, int lastWordExcl) {}

	/** Стиль слова оригинала: по первой букве/цифре (пунктуация не перекрашивает всё слово). */
	private static Style wordStyle(Style[] styles, String text, int from, int to) {
		int p = from;
		while (p < to && !Character.isLetterOrDigit(text.charAt(p))) p++;
		if (p >= to) p = from;
		return styleAt(styles, p);
	}

	/**
	 * Разбить промежуток на цветовые блоки оригинала и распределить между ними целые слова перевода.
	 * Границы блоков выравниваются по относительной длине, поэтому цвет не «режется» посреди слова.
	 */
	private static void fillGapByRuns(Style[] origStyles, String origFull, int oStart, int oEnd, Style[] result, String transText, int tStart, int tEnd) {
		List<int[]> ow = wordSpans(origFull, oStart, oEnd);
		List<int[]> tw = wordSpans(transText, tStart, tEnd);
		if (ow.isEmpty() || tw.isEmpty()) {
			fillGap(origStyles, oStart, oEnd, result, tStart, tEnd);
			return;
		}
		List<RunSeg> runs = new ArrayList<>();
		for (int i = 0; i < ow.size(); i++) {
			int[] sp = ow.get(i);
			Style ws = wordStyle(origStyles, origFull, sp[0], sp[1]);
			if (!runs.isEmpty() && runs.get(runs.size() - 1).style().equals(ws)) {
				RunSeg last = runs.get(runs.size() - 1);
				runs.set(runs.size() - 1, new RunSeg(last.style(), last.firstWord(), i + 1));
			} else {
				runs.add(new RunSeg(ws, i, i + 1));
			}
		}
		int R = runs.size(), W = tw.size();
		if (R == 1) {
			Style s = runs.get(0).style();
			for (int k = tStart; k < tEnd; k++) result[k] = s;
			return;
		}
		double oLen = Math.max(1, oEnd - oStart), tLen = Math.max(1, tEnd - tStart);
		double oWords = Math.max(1, ow.size()), tWords = Math.max(1, tw.size());
		double[] of = new double[R];
		double[] ofRank = new double[R];
		for (int r = 0; r < R - 1; r++) {
			int last = runs.get(r).lastWordExcl() - 1;
			of[r] = (ow.get(last)[1] - oStart) / oLen;
			ofRank[r] = runs.get(r).lastWordExcl() / oWords;
		}
		boolean strict = W >= R;
		final int INF = 1_000_000;
		int[][] dp = new int[R + 1][W + 1];
		int[][] prev = new int[R + 1][W + 1];
		for (int r = 0; r <= R; r++) {
			Arrays.fill(dp[r], INF);
			Arrays.fill(prev[r], -1);
		}
		dp[0][0] = 0;
		for (int r = 0; r < R; r++) {
			for (int j = 0; j <= W; j++) {
				if (dp[r][j] >= INF) continue;
				int minK = strict ? j + 1 : j;
				int maxK = W - (strict ? (R - 1 - r) : 0);
				for (int k = minK; k <= maxK; k++) {
					if (r == R - 1 && k != W) continue;
					int cost = dp[r][j];
					if (r < R - 1) {
						double tf = transFrac(tw, tStart, tLen, k);
						double tfRank = (double) k / tWords;
						double diff = Math.abs(of[r] - tf);
						double diffRank = Math.abs(ofRank[r] - tfRank);
						// Главный вес — доле слов: при равном числе слов граница блока совпадает точно.
						// Длина символов лишь уточняет, когда в переводе слов меньше или больше.
						cost += (int) Math.round((diffRank * diffRank * 0.8 + diff * diff * 0.2) * 1000);
					}
					if (k == j) cost += 250 + (R - 1 - r) * 600;
					if (cost < dp[r + 1][k]) {
						dp[r + 1][k] = cost;
						prev[r + 1][k] = j;
					}
				}
			}
		}
		if (dp[R][W] >= INF) {
			fillGap(origStyles, oStart, oEnd, result, tStart, tEnd);
			return;
		}
		int[] cut = new int[R + 1];
		cut[R] = W;
		for (int r = R - 1; r >= 0; r--) {
			int j = prev[r + 1][cut[r + 1]];
			if (j < 0) { fillGap(origStyles, oStart, oEnd, result, tStart, tEnd); return; }
			cut[r] = j;
		}
		for (int r = 0; r < R; r++) {
			int a = cut[r], b = cut[r + 1];
			// a/b могут быть 0 или W (пустой цветовой блок при W < R) — не выходим за границы tw.
			int cs = a <= 0 ? tStart : (a >= W ? tEnd : tw.get(a)[0]);
			int ce = b <= 0 ? tStart : (b >= W ? tEnd : tw.get(b)[0]);
			if (ce <= cs) continue;
			Style s = runs.get(r).style();
			for (int k = cs; k < ce; k++) result[k] = s;
		}
	}

	private static double transFrac(List<int[]> tw, int tStart, double tLen, int k) {
		if (k <= 0) return 0;
		if (k >= tw.size()) return 1;
		return (tw.get(k - 1)[1] - tStart) / tLen;
	}

	/** Непробельные токены (слова вместе с пунктуацией) в диапазоне строки. */
	private static List<int[]> wordSpans(String text, int from, int to) {
		List<int[]> out = new ArrayList<>();
		int i = Math.max(0, from), end = Math.min(text.length(), to);
		while (i < end) {
			while (i < end && Character.isWhitespace(text.charAt(i))) i++;
			if (i >= end) break;
			int st = i;
			while (i < end && !Character.isWhitespace(text.charAt(i))) i++;
			out.add(new int[]{st, i});
		}
		return out;
	}

	private static void fillGap(Style[] origStyles, int oStart, int oEnd, Style[] result, int tStart, int tEnd) {
		if (tEnd <= tStart) return;
		if (oEnd <= oStart) {
			Style s = styleAt(origStyles, Math.max(0, oStart - 1));
			for (int k = tStart; k < tEnd; k++) result[k] = s;
			return;
		}
		int oLen = oEnd - oStart, tLen = tEnd - tStart;
		for (int k = 0; k < tLen; k++) {
			double frac = (k + 0.5) / tLen;
			int oi = oStart + (int) Math.floor(frac * oLen);
			if (oi >= oEnd) oi = oEnd - 1;
			if (oi < oStart) oi = oStart;
			result[tStart + k] = styleAt(origStyles, oi);
		}
	}

	private static void fillAnchor(Style[] origStyles, int oStart, int oEnd, Style[] result, int tStart, int tEnd) {
		if (tEnd <= tStart) return;
		int oLen = Math.max(1, oEnd - oStart), tLen = tEnd - tStart;
		for (int k = 0; k < tLen; k++) {
			int oi = oStart + (int) Math.floor((k + 0.5) * oLen / tLen);
			if (oi >= oEnd) oi = oEnd - 1;
			if (oi < oStart) oi = oStart;
			result[tStart + k] = styleAt(origStyles, oi);
		}
	}

	// ------------------------------------------------------------------ HOVER / debug

	/** Оставить оригинальный текст и стили, навесив hover с переведённым текстом (режим чата HOVER). */
	public static Component withHover(Component original, Component hover) {
		if (original == null) return hover == null ? Component.empty() : hover;
		if (hover == null) return original;
		List<Run> runs = flatten(original);
		if (runs.isEmpty()) return Component.literal(plain(original)).withStyle(Style.EMPTY.withHoverEvent(new HoverEvent.ShowText(hover)));
		MutableComponent out = Component.empty();
		for (Run r : runs) {
			out.append(Component.literal(r.text()).withStyle(sanitize(r.style(), true, hover)));
		}
		return out;
	}

	/** Простой литерал с цветом (для служебных строк). */
	public static MutableComponent literal(String text, int color) {
		return Component.literal(text).withStyle(Style.EMPTY.withColor(color));
	}

	/** Короткое описание сегментов для debug-лога (без API-ключей). */
	public static String describe(Component c) {
		StringBuilder b = new StringBuilder();
		for (Run r : flatten(c)) {
			if (b.length() > 0) b.append(" | ");
			Style s = r.style();
			String style = "";
			if (s.getColor() != null) style += "#" + Integer.toHexString(s.getColor().getValue());
			if (s.isBold()) style += ",b";
			if (s.isItalic()) style += ",i";
			if (s.isUnderlined()) style += ",u";
			if (s.isStrikethrough()) style += ",s";
			if (s.isObfuscated()) style += ",o";
			b.append('[').append(style).append("] ").append(r.text().replace("\n", "\\n"));
		}
		return b.toString();
	}
}
