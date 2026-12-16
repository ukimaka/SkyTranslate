package ru.skytranslate.core.data;

/** Шаблон названия (patterns*.csv). Пока хранится как данные; применением занимается сервис. */
public record PatternEntry(String en, String ru, String m, String f, String n, String pl, String kind, String file) {}
