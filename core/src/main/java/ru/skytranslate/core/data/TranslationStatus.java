package ru.skytranslate.core.data;

/** Статус перевода в базе/кэше. */
public enum TranslationStatus {
	MANUAL, REVIEW, AUTO, KEEP, TODO;

	public static TranslationStatus parse(String raw) {
		if (raw == null) return null;
		String s = raw.trim().toUpperCase(java.util.Locale.ROOT);
		return switch (s) {
			case "MANUAL", "TRANSLATED", "APPROVED", "DONE", "CONFIRMED" -> MANUAL;
			case "REVIEW", "UNCONFIRMED", "CHECK" -> REVIEW;
			case "AUTO", "LLM" -> AUTO;
			case "KEEP", "SKIP", "NO_TRANSLATE", "DO_NOT_TRANSLATE" -> KEEP;
			default -> null;
		};
	}

	public boolean isManual() { return this == MANUAL; }
	public boolean isTrusted() { return this == MANUAL || this == AUTO; }
	public boolean isMissing() { return this == TODO || this == null; }
}
