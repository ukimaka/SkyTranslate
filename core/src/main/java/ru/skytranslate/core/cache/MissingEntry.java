package ru.skytranslate.core.cache;

/** Строка сборщика непереведённого. */
public record MissingEntry(String kind, String sourceText, String normalized, String surface, int count, long firstSeen, long lastSeen) {}
