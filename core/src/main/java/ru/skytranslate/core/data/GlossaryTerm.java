package ru.skytranslate.core.data;

/** Термин глоссария. KEEP-термины защищаются плейсхолдерами при отправке в LLM. */
public record GlossaryTerm(String termEn, String termRu, String status, boolean keep, String notes) {
	public boolean translatable() { return !keep && termRu != null && !termRu.isBlank(); }
}
