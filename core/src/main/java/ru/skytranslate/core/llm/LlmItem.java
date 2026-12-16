package ru.skytranslate.core.llm;

import ru.skytranslate.core.service.TranslationKind;

/** Одна строка, отправляемая в LLM (уже с плейсхолдерами). */
public record LlmItem(String id, TranslationKind kind, String maskedText) {}
