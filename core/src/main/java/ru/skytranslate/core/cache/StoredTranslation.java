package ru.skytranslate.core.cache;

/** Запись кэша: ручная правка или auto-перевод LLM. */
public record StoredTranslation(String cacheKey, String kind, String sourceText, String normalized,
		String translation, String source, String status, String context, String model, String promptHash,
		long updatedAt) {
	public boolean isUser() { return "USER".equals(source); }
}
