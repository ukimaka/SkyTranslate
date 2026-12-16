package ru.skytranslate.mc;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import ru.skytranslate.core.text.TextNormalizer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

	// ------------------------------------------------------------------ rebuild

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
		Style[] mapped = mapCoreStyles(origCore, origStyles, lead, transCore);

		MutableComponent out = Component.empty();
		appendRange(out, runs, 0, lead, stripHover, hoverOriginal);
		for (Run r : runsFromStyles(transCore, mapped)) {
			out.append(Component.literal(r.text()).withStyle(sanitize(r.style(), stripHover, hoverOriginal)));
		}
		appendRange(out, runs, trail, plain.length(), stripHover, hoverOriginal);
		return out;
	}

	private static MutableComponent styled(List<Run> runs, boolean stripHover, Component hoverOriginal) {
		MutableComponent out = Component.empty();
		for (Run r : runs) {
			if (r.text().isEmpty()) continue;
			out.append(Component.literal(r.text()).withStyle(sanitize(r.style(), stripHover, hoverOriginal)));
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
			if (!sub.isEmpty()) out.append(Component.literal(sub).withStyle(sanitize(r.style(), stripHover, hoverOriginal)));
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
	 * Если модель потеряла иконки внутри строки (не по краям), вернуть их рядом с ближайшим якорем:
	 * после предыдущего числа/латинского токена, иначе перед следующим, иначе в конец.
	 */
	private static String restoreInteriorIcons(String origCore, String transCore) {
		try {
			List<Tok> ots = tokenize(origCore);
			List<Tok> tts = tokenize(transCore);
			Map<String, Integer> transIconCount = new LinkedHashMap<>();
			for (Tok t : tts) if (t.kind == K_ICON) transIconCount.merge(t.key, 1, Integer::sum);
			List<Tok> missing = new ArrayList<>();
			Map<String, Integer> used = new LinkedHashMap<>();
			for (Tok o : ots) {
				if (o.kind != K_ICON) continue;
				int have = transIconCount.getOrDefault(o.key, 0);
				int already = used.getOrDefault(o.key, 0);
				if (already < have) used.put(o.key, already + 1);
				else missing.add(o);
			}
			if (missing.isEmpty()) return transCore;
			String cur = transCore;
			for (Tok icon : missing) {
				List<Tok> ct = tokenize(cur);
				int insertAt = -1;
				// 1) после предыдущего не-иконочного токена, который есть в переводе
				int oi = ots.indexOf(icon);
				for (int i = oi - 1; i >= 0; i--) {
					Tok prev = ots.get(i);
					if (prev.kind == K_ICON) continue;
					int at = findTokenEnd(ct, prev);
					if (at >= 0) { insertAt = at; break; }
				}
				// 2) перед следующим не-иконочным токеном
				if (insertAt < 0) {
					for (int i = oi + 1; i < ots.size(); i++) {
						Tok next = ots.get(i);
						if (next.kind == K_ICON) continue;
						int at = findTokenStart(ct, next);
						if (at >= 0) { insertAt = at; break; }
					}
				}
				if (insertAt < 0) insertAt = cur.length();
				boolean spaceBefore = insertAt > 0 && !Character.isWhitespace(cur.charAt(insertAt - 1));
				boolean spaceAfter = insertAt < cur.length() && !Character.isWhitespace(cur.charAt(insertAt));
				String ins = (spaceBefore ? " " : "") + icon.key + (spaceAfter ? " " : "");
				cur = cur.substring(0, insertAt) + ins + cur.substring(insertAt);
			}
			return cur;
		} catch (Throwable t) {
			return transCore;
		}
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

	private record Anchor(int oStart, int oEnd, int tStart, int tEnd) {}

	private static Style[] mapCoreStyles(String origCore, Style[] origStyles, int origOffset, String transCore) {
		Style[] result = new Style[transCore.length()];
		List<Tok> ot = tokenize(origCore);
		List<Tok> tt = tokenize(transCore);
		List<Anchor> anchors = new ArrayList<>();
		int cursor = 0;
		for (Tok o : ot) {
			for (int j = cursor; j < tt.size(); j++) {
				Tok t = tt.get(j);
				if (keyMatch(o, t)) {
					anchors.add(new Anchor(o.start, o.end, t.start, t.end));
					cursor = j + 1;
					break;
				}
			}
		}
		// Клавиши (RIGHT CLICK → ПКМ, LEFT CLICK → ЛКМ и т.п.) — отдельные смысловые якоря:
		// иначе при смене числа слов жирный жёлтый стиль «RIGHT CLICK» наезжает на часть названия способности.
		anchors.addAll(keybindAnchors(origCore, transCore));
		if (!anchors.isEmpty()) {
			// Убираем пересечения (например, RIGHT CLICK как два латинских токена и как клавиша),
			// затем сортируем по оригиналу и оставляем монотонную цепочку.
			List<Anchor> keyAnchors = keybindAnchors(origCore, transCore);
			List<Anchor> cleaned = new ArrayList<>();
			for (Anchor a : anchors) {
				boolean key = keyAnchors.contains(a);
				if (keyAnchors.contains(a)) continue;
				cleaned.add(a);
			}
			for (Anchor a : keyAnchors) if (!overlapsAny(a.oStart, a.oEnd, cleaned)) cleaned.add(a);
			cleaned.sort((a, b) -> Integer.compare(a.oStart, b.oStart));
			List<Anchor> mono = new ArrayList<>();
			int lastO = -1, lastT = -1;
			for (Anchor a : cleaned) {
				if (a.oStart >= lastO && a.tStart >= lastT) {
					mono.add(a);
					lastO = a.oEnd;
					lastT = a.tEnd;
				}
			}
			anchors = mono;
		}
		if (anchors.isEmpty()) {
			fillGapSmart(origStyles, origCore, origOffset, origOffset + origCore.length(), result, transCore, 0, transCore.length());
		} else {
			int oPos = 0, tPos = 0;
			for (Anchor a : anchors) {
				fillGapSmart(origStyles, origCore, origOffset + oPos, origOffset + a.oStart, result, transCore, tPos, a.tStart);
				fillAnchor(origStyles, origOffset + a.oStart, origOffset + a.oEnd, result, a.tStart, a.tEnd);
				oPos = a.oEnd;
				tPos = a.tEnd;
			}
			fillGapSmart(origStyles, origCore, origOffset + oPos, origOffset + origCore.length(), result, transCore, tPos, transCore.length());
		}
		for (int i = 0; i < result.length; i++) if (result[i] == null) result[i] = styleAt(origStyles, origOffset);
		return result;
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
			out.add(new Anchor(o.get(i)[0], o.get(i)[1], t.get(i)[0], t.get(i)[1]));
		}
		return out;
	}

	private static boolean overlapsAny(int start, int end, List<Anchor> anchors) {
		for (Anchor a : anchors) if (start < a.oEnd && end > a.oStart) return true;
		return false;
	}

	/**
	 * Заливка промежутка между якорями. Если в оригинале один стиль — просто он.
	 * Если стилей несколько:
	 *  - градиент (много коротких цветовых сегментов) — плавно по символам;
	 *  - иначе — по словам: каждое переведённое слово получает стиль соответствующего слова оригинала,
	 *    поэтому цвет не «разрезает» слово пополам («Тво|й»).
	 */
	private static void fillGapSmart(Style[] origStyles, String origText, int oStart, int oEnd, Style[] result, String transText, int tStart, int tEnd) {
		if (tEnd <= tStart) return;
		if (oEnd <= oStart) {
			Style s = styleAt(origStyles, Math.max(0, oStart - 1));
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
		fillGapByWords(origStyles, origText, oStart, oEnd, result, transText, tStart, tEnd);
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
		if (changes >= 5) return true;
		int len = to - from;
		return changes >= 3 && len <= (changes + 1) * 2.4;
	}

	private static void fillGapByWords(Style[] origStyles, String origText, int oStart, int oEnd, Style[] result, String transText, int tStart, int tEnd) {
		List<int[]> ow = wordSpans(origText, oStart, oEnd);
		List<int[]> tw = wordSpans(transText, tStart, tEnd);
		if (ow.isEmpty() || tw.isEmpty()) {
			fillGap(origStyles, oStart, oEnd, result, tStart, tEnd);
			return;
		}
		for (int i = 0; i < tw.size(); i++) {
			int chunkStart = i == 0 ? tStart : tw.get(i)[0];
			int chunkEnd = i + 1 < tw.size() ? tw.get(i + 1)[0] : tEnd;
			if (chunkEnd <= chunkStart) continue;
			int oi = (int) Math.floor((i + 0.5) * ow.size() / tw.size());
			if (oi < 0) oi = 0;
			if (oi >= ow.size()) oi = ow.size() - 1;
			int[] owSpan = ow.get(oi);
			int wordFrom = owSpan[0], wordTo = owSpan[1];
			if (!hasStyleChange(origStyles, wordFrom, wordTo)) {
				Style s = styleAt(origStyles, wordFrom);
				for (int k = chunkStart; k < chunkEnd; k++) result[k] = s;
			} else {
				// Внутри одного слова оригинала несколько стилей — распределяем по символам,
				// но только в пределах этого слова, без выхода на соседние.
				int oLen = Math.max(1, wordTo - wordFrom), tLen = chunkEnd - chunkStart;
				for (int k = 0; k < tLen; k++) {
					int oi2 = wordFrom + (int) Math.floor((k + 0.5) * oLen / tLen);
					if (oi2 >= wordTo) oi2 = wordTo - 1;
					result[chunkStart + k] = styleAt(origStyles, oi2);
				}
			}
		}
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
