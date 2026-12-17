package ru.skytranslate.mc.ui;

import com.mojang.blaze3d.platform.InputConstants;

/**
 * Отображение клавиш для виджетов-клавиш.
 *
 * <p>Соглашение: для клавиш меню и глубокого перевода «не задано» — код &lt;= 0;
 * для показа оригинала -1 — Alt (по умолчанию), -2 — не задано, иначе код клавиатуры.
 * Код 0 — это InputConstants.UNKNOWN (клавиша снята).</p>
 */
public final class KeyNames {
	private KeyNames() {}

	/** Название клавиши по коду; для неположительных кодов — «Не задано». */
	public static String keyName(int code) {
		if (code <= 0) return "Не задано";
		try {
			String s = InputConstants.Type.KEYBOARD.getOrCreate(code).getDisplayName().getString();
			if (s == null || s.isBlank()) return "Клавиша " + code;
			if (s.contains("unknown") || s.toLowerCase(java.util.Locale.ROOT).contains("неизвест")) return "Не задано";
			return s;
		} catch (Throwable t) {
			return "Клавиша " + code;
		}
	}

	public static String menuKeyName(int code) {
		return keyName(code);
	}

	public static boolean menuKeyUnset(int code) {
		return code <= 0;
	}

	public static String originalKeyName(int code) {
		if (code == -1) return "Alt";
		if (code == -2) return "Не задано";
		return keyName(code);
	}

	public static boolean originalKeyUnset(int code) {
		return code == -2 || code == 0;
	}
}
