package ru.skytranslate.core.text;

/** Термин, встретившийся в тексте: английская форма и её русский перевод из ручной базы. */
public record TermHint(String en, String ru) {
	public TermHint {
		en = en == null ? "" : en;
		ru = ru == null ? "" : ru;
	}
}
