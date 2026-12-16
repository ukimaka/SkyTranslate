package ru.skytranslate.core.validate;

import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.data.GlossaryTerm;
import ru.skytranslate.core.data.ItemEntry;
import ru.skytranslate.core.text.TextNormalizer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Проверка ручной базы без перезагрузки и без изменения CSV:
 * пустые/подозрительные переводы, дубли, латиница в русских строках, статусы, глоссарий, статы, способности, род.
 * Отчёт пишется в config/skytranslate/check-report.txt (вызывающий код передаёт путь).
 */
public final class BaseValidator {
	private BaseValidator() {}

	public record Report(int errors, int warnings, List<String> lines, String summary) {
		public String text() { return String.join("\n", lines); }
	}

	private static final int MAX_LIST = 40;

	public static Report validate(BaseData b) {
		List<String> errors = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		Map<String, String> notes = new LinkedHashMap<>();
		if (b == null) {
			errors.add("База не загружена");
			return new Report(1, 0, List.of("Проверка базы SkyTranslate", "Ошибки: 1", "- База не загружена"), "ошибок: 1, предупреждений: 0");
		}
		// 1. Предупреждения загрузчика (битые CSV и т.п.)
		for (String w : b.warnings) warnings.add("Загрузчик: " + w);

		// 2. Предметы/сущности
		int manualNames = 0, manualLore = 0, keepNames = 0, reviewNames = 0, withLoreEn = 0;
		Map<String, List<ItemEntry>> names = new HashMap<>();
		Map<String, List<ItemEntry>> ids = new HashMap<>();
		List<String> latinNames = new ArrayList<>(), badGender = new ArrayList<>(), statusOdd = new ArrayList<>();
		for (ItemEntry e : b.byName.values()) {
			if (e == null || e.nameEn == null || e.nameEn.isBlank()) continue;
			names.computeIfAbsent(TextNormalizer.normalizeKey(e.nameEn), k -> new ArrayList<>()).add(e);
			if (!e.id.isBlank()) ids.computeIfAbsent(e.id, k -> new ArrayList<>()).add(e);
			if (e.isNameManual()) manualNames++;
			if (e.isLoreManual()) manualLore++;
			if (e.isNameKeep()) keepNames++;
			if (e.isNameReview()) reviewNames++;
			if (e.loreEn != null && !e.loreEn.isBlank()) withLoreEn++;
			if (e.isNameManual() && hasUnexpectedLatin(e.ruName)) latinNames.add(e.nameEn + " → " + e.ruName);
			if (e.gender != null && !e.gender.isBlank()) {
				String g = e.gender.trim().toLowerCase(Locale.ROOT);
				if (!(g.equals("m") || g.equals("f") || g.equals("n") || g.equals("pl") || g.equals("м") || g.equals("ж") || g.equals("ср") || g.equals("мн"))) {
					badGender.add(e.nameEn + ": «" + e.gender + "»");
				}
			}
			if (e.isNameManual() && e.isNameKeep()) statusOdd.add(e.nameEn + ": одновременно MANUAL и KEEP");
			if (e.isNameKeep() && !e.ruName.isBlank()) statusOdd.add(e.nameEn + ": KEEP, но заполнен ru_name");
			if (e.isNameReview() && e.ruName.isBlank()) statusOdd.add(e.nameEn + ": REVIEW без текста");
			if (e.ruName != null && e.ruName.contains("⟦")) statusOdd.add(e.nameEn + ": в ru_name остались плейсхолдеры");
		}
		for (var en : names.entrySet()) {
			if (en.getValue().size() > 1) {
				Set<String> rus = new HashSet<>();
				for (ItemEntry e : en.getValue()) if (!e.ruName.isBlank()) rus.add(e.ruName);
				if (rus.size() > 1) {
					warnings.add("Одинаковое имя «" + en.getValue().get(0).nameEn + "» у " + en.getValue().size()
							+ " записей с разными переводами: " + String.join(" | ", rus));
				}
			}
		}
		for (var id : ids.entrySet()) {
			if (id.getValue().size() > 1) {
				Set<String> files = new HashSet<>();
				for (ItemEntry e : id.getValue()) files.add(e.file);
				if (files.size() > 1) warnings.add("ID «" + id.getKey() + "» встречается в нескольких файлах: " + String.join(", ", files));
			}
		}
		if (!latinNames.isEmpty()) warnings.add("Латиница в ручных названиях (" + latinNames.size() + "): " + sample(latinNames));
		if (!badGender.isEmpty()) warnings.add("Нестандартный род (" + badGender.size() + "): " + sample(badGender));
		if (!statusOdd.isEmpty()) errors.add("Противоречивые статусы/тексты (" + statusOdd.size() + "): " + sample(statusOdd));

		// 3. Статы
		List<String> statProblems = new ArrayList<>();
		for (var e : b.stats.entrySet()) {
			if (e.getValue() == null || e.getValue().isBlank()) statProblems.add(e.getKey() + ": пустой перевод");
			else if (hasUnexpectedLatin(e.getValue())) statProblems.add(e.getKey() + " → " + e.getValue() + " (латиница)");
		}
		if (!statProblems.isEmpty()) warnings.add("Статы (" + statProblems.size() + "): " + sample(statProblems));

		// 4. Способности
		List<String> abilityProblems = new ArrayList<>();
		for (var e : b.abilities.entrySet()) {
			if (e.getValue() == null || e.getValue().isBlank()) abilityProblems.add(e.getKey() + ": пустой перевод");
			else if (hasUnexpectedLatin(e.getValue())) abilityProblems.add(e.getKey() + " → " + e.getValue() + " (латиница)");
		}
		if (!abilityProblems.isEmpty()) warnings.add("Способности (" + abilityProblems.size() + "): " + sample(abilityProblems));

		// 5. Глоссарий
		Map<String, List<GlossaryTerm>> gTerms = new TreeMap<>();
		int gApproved = 0, gKeep = 0, gOther = 0;
		List<String> gProblems = new ArrayList<>();
		Set<String> allowedStatuses = Set.of("APPROVED", "MANUAL", "PROPOSED", "TODO", "DRAFT", "REVIEW", "DISPUTED", "REJECTED", "USER", "");
		for (GlossaryTerm t : b.glossary) {
			if (t == null || t.termEn() == null || t.termEn().isBlank()) { gProblems.add("пустой термин"); continue; }
			gTerms.computeIfAbsent(TextNormalizer.normalizeKey(t.termEn()), k -> new ArrayList<>()).add(t);
			String st = t.status() == null ? "" : t.status().trim().toUpperCase(Locale.ROOT);
			if (!allowedStatuses.contains(st)) gProblems.add(t.termEn() + ": неизвестный статус «" + t.status() + "»");
			if (st.equals("APPROVED") || st.equals("MANUAL") || st.equals("USER")) {
				if (t.keep()) { gKeep++; if (t.termRu() != null && !t.termRu().isBlank() && !t.termRu().equalsIgnoreCase(t.termEn())) gProblems.add(t.termEn() + ": KEEP, но указан перевод «" + t.termRu() + "»"); }
				else { gApproved++; if (t.termRu() == null || t.termRu().isBlank()) gProblems.add(t.termEn() + ": APPROVED без перевода"); }
			} else gOther++;
		}
		for (var e : gTerms.entrySet()) {
			if (e.getValue().size() > 1) {
				Set<String> variants = new HashSet<>();
				for (GlossaryTerm t : e.getValue()) variants.add(t.termEn() + "→" + (t.termRu() == null ? "" : t.termRu()) + "/" + (t.status() == null ? "" : t.status()));
				if (variants.size() > 1) warnings.add("Дубли терминов глоссария: " + String.join(" | ", variants));
			}
		}
		if (!gProblems.isEmpty()) warnings.add("Глоссарий (" + gProblems.size() + "): " + sample(gProblems));

		// 5b. Расхождения между ручными статами/способностями и глоссарием (одно EN — разные RU).
		Map<String, GlossaryTerm> approvedGlossary = new HashMap<>();
		for (GlossaryTerm t : b.glossary) {
			if (t == null || t.termEn() == null || t.termEn().isBlank() || t.keep()) continue;
			String st = t.status() == null ? "" : t.status().trim().toUpperCase(Locale.ROOT);
			if (!(st.equals("APPROVED") || st.equals("MANUAL") || st.equals("USER"))) continue;
			if (t.termRu() == null || t.termRu().isBlank()) continue;
			approvedGlossary.putIfAbsent(TextNormalizer.normalizeKey(t.termEn()), t);
		}
		List<String> statGlossaryMismatch = new ArrayList<>();
		for (var e : b.stats.entrySet()) {
			GlossaryTerm g = approvedGlossary.get(e.getKey());
			if (g != null && e.getValue() != null && !e.getValue().isBlank() && !g.termRu().trim().equalsIgnoreCase(e.getValue().trim())) {
				statGlossaryMismatch.add("стат «" + strippedTerm(g.termEn()) + "»: статистика → «" + e.getValue() + "», глоссарий → «" + g.termRu() + "»");
			}
		}
		for (var e : b.abilities.entrySet()) {
			GlossaryTerm g = approvedGlossary.get(e.getKey());
			if (g != null && e.getValue() != null && !e.getValue().isBlank() && !g.termRu().trim().equalsIgnoreCase(e.getValue().trim())) {
				statGlossaryMismatch.add("способность «" + strippedTerm(g.termEn()) + "»: ability_names → «" + e.getValue() + "», глоссарий → «" + g.termRu() + "»");
			}
		}
		if (!statGlossaryMismatch.isEmpty()) {
			warnings.add("Расхождения статы/способности ↔ глоссарий (" + statGlossaryMismatch.size() + "): " + sample(statGlossaryMismatch)
					+ ". В tooltip приоритет у SkyBlock_stats.csv/ability_names.csv; глоссарий влияет на LLM-подсказки. Можно согласовать или перекрыть в редакторе глоссария.");
		}

		// 6. KEEP-термины и итог
		if (b.keepTerms == null || b.keepTerms.isEmpty()) warnings.add("Нет KEEP-терминов (SkyBlock и т.п.) — проверь glossary_draft.csv");
		int manualTotal = 0;
		for (ItemEntry e : b.byName.values()) if (e.isNameManual() || e.isLoreManual()) manualTotal++;
		notes.put("Версия базы", String.valueOf(b.dataVersion));
		notes.put("Формат", String.valueOf(b.formatVersion));
		notes.put("Названий в базе", String.valueOf(b.byName.size()));
		notes.put("Ручных названий", String.valueOf(manualNames));
		notes.put("Ручного lore", String.valueOf(manualLore));
		notes.put("Записей с lore_en", String.valueOf(withLoreEn));
		notes.put("KEEP-названий", String.valueOf(keepNames));
		notes.put("REVIEW-названий", String.valueOf(reviewNames));
		notes.put("Статов", b.stats.size() + " (ручных)");
		notes.put("Способностей", String.valueOf(b.abilities.size()));
		notes.put("Глоссарий", "APPROVED=" + gApproved + ", KEEP=" + gKeep + ", прочих=" + gOther + ", всего=" + b.glossary.size());
		notes.put("KEEP-терминов", String.valueOf(b.keepTerms == null ? 0 : b.keepTerms.size()));
		notes.put("Терминов для LLM", String.valueOf(b.pretranslatedTerms == null ? 0 : b.pretranslatedTerms.size()));

		List<String> lines = new ArrayList<>();
		lines.add("SkyTranslate — проверка базы");
		lines.add("Ошибки: " + errors.size() + ", предупреждения: " + warnings.size());
		lines.add("");
		lines.add("== Сводка ==");
		for (var n : notes.entrySet()) lines.add(n.getKey() + ": " + n.getValue());
		lines.add("");
		lines.add("== Ошибки ==");
		if (errors.isEmpty()) lines.add("нет");
		else for (String s : errors) lines.add("- " + s);
		lines.add("");
		lines.add("== Предупреждения ==");
		if (warnings.isEmpty()) lines.add("нет");
		else for (String s : warnings) lines.add("- " + s);
		lines.add("");
		lines.add("Примечание: пустые ru_name/ru_lore — это нормально, они переводятся через LLM. Проверка не меняет CSV и базу.");
		lines.add("Сгенерировано: " + java.time.Instant.now().toString());
		String summary = "ошибок: " + errors.size() + ", предупреждений: " + warnings.size();
		return new Report(errors.size(), warnings.size(), lines, summary);
	}

	/** Латиница, не являющаяся допустимой (бренды, KEEP-термины, римские цифры, аббревиатуры). */
	private static boolean hasUnexpectedLatin(String s) {
		if (s == null || s.isBlank()) return false;
		// Разрешённые фрагменты: SkyBlock, Hypixel, URL, команды, римские цифры, KEEP-термины.
		String t = s.replaceAll("https?://\\S+", " ")
				.replaceAll("/[a-zA-Z0-9_]+", " ")
				.replaceAll("\\b(?:SkyBlock|Hypixel|NEU|MVP|VIP|VIP\\+|MVP\\+|MVP\\+\\+|YouTube|Twitch|Discord|GitHub)\\b", " ")
				.replaceAll("\\b[IVXLCDM]+\\b", " ");
		for (int i = 0; i < t.length(); i++) {
			char c = t.charAt(i);
			if (c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z') return true;
		}
		return false;
	}

	private static String strippedTerm(String term) {
		if (term == null) return "";
		return term.trim();
	}

	private static String sample(List<String> list) {
		if (list.size() <= 12) return String.join("; ", list);
		return String.join("; ", list.subList(0, 12)) + "; … и ещё " + (list.size() - 12);
	}
}
