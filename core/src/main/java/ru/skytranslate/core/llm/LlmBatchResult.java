package ru.skytranslate.core.llm;

import java.util.Map;

/** Результат одного запроса к провайдеру. */
public final class LlmBatchResult {
	public final boolean ok;
	public final Map<String, String> translations;
	public final int promptTokens;
	public final int completionTokens;
	public final String error;
	public final int httpStatus;

	public LlmBatchResult(boolean ok, Map<String, String> translations, int promptTokens, int completionTokens, String error, int httpStatus) {
		this.ok = ok;
		this.translations = translations == null ? Map.of() : translations;
		this.promptTokens = promptTokens;
		this.completionTokens = completionTokens;
		this.error = error == null ? "" : error;
		this.httpStatus = httpStatus;
	}

	public static LlmBatchResult error(String message, int httpStatus) {
		return new LlmBatchResult(false, Map.of(), 0, 0, message, httpStatus);
	}
}
