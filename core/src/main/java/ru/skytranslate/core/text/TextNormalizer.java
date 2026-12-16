package ru.skytranslate.core.text;

import java.text.Normalizer;
import java.util.Locale;

/** Нормализация текста для поиска в базе и кэше. */
public final class TextNormalizer {
	private TextNormalizer() {}

	/** Убирает legacy-коды § и невидимые символы, сохраняя обычный текст и переводы строк. */
	public static String stripFormatting(String s) {
		if (s == null || s.isEmpty()) return "";
		StringBuilder b = new StringBuilder(s.length());
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\u00a7') { i++; continue; } // § + код
			if (c == '\u00a0') { b.append(' '); continue; }
			if (c == '\u200b' || c == '\u200c' || c == '\u200d' || c == '\u200e' || c == '\u200f'
					|| c == '\u202a' || c == '\u202b' || c == '\u202c' || c == '\u202d' || c == '\u202e'
					|| c == '\u2060' || c == '\ufeff') continue;
			if (c < 0x20 && c != '\n' && c != '\t') continue;
			b.append(c);
		}
		return b.toString();
	}

	/** Нормализованный ключ для точного поиска: без цветов/невидимок, нижний регистр, один пробел. */
	public static String normalizeKey(String s) {
		String t = stripFormatting(s);
		t = Normalizer.normalize(t, Normalizer.Form.NFC);
		StringBuilder b = new StringBuilder(t.length());
		boolean space = false;
		for (int i = 0; i < t.length(); i++) {
			char c = t.charAt(i);
			if (Character.isWhitespace(c)) {
				if (!space && b.length() > 0) { b.append(' '); space = true; }
			} else {
				b.append(Character.toLowerCase(c));
				space = false;
			}
		}
		int len = b.length();
		while (len > 0 && b.charAt(len - 1) == ' ') len--;
		return b.substring(0, len);
	}

	/** Текст для показа: без §-кодов, без невидимок, пробелы по краям убраны. */
	/** Убрать случайные знаки ударения, которые LLM иногда ставит (Куби́зм -> Кубизм). */
	public static String stripStress(String s) {
		if (s == null || s.isEmpty()) return s;
		if (s.indexOf('\u0301') < 0 && s.indexOf('\u0341') < 0 && s.indexOf('\u00b4') < 0) return s;
		return s.replace("\u0301", "").replace("\u0341", "").replace("\u00b4", "");
	}

	public static String clean(String s) {
		String t = stripFormatting(s);
		t = Normalizer.normalize(t, Normalizer.Form.NFC);
		return t.trim();
	}

	/** Нормализация для сравнения имён без учёта регистра, но с сохранением букв. */
	public static String fold(String s) { return normalizeKey(s); }

	public static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
}
