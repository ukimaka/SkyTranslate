package ru.skytranslate.core.data;

/** Пользовательский термин глоссария (хранится в SQLite поверх базы; базу не меняет). */
public record UserGlossaryTerm(String termEn, String termRu, boolean keep, String notes) {
	public UserGlossaryTerm {
		termEn = termEn == null ? "" : termEn.trim();
		termRu = termRu == null ? "" : termRu.trim();
		notes = notes == null ? "" : notes.trim();
	}
}
