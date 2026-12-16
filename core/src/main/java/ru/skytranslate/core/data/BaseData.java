package ru.skytranslate.core.data;

import ru.skytranslate.core.text.TermHint;
import ru.skytranslate.core.text.TextNormalizer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Загруженная база переводов: предметы, NPC/мобы/локации, статы, способности, глоссарий. */
public final class BaseData {
	public String dataVersion = "";
	public int formatVersion = 1;
	public final Map<String, ItemEntry> byId = new LinkedHashMap<>();
	/** Все сущности по нормализованному английскому имени; ручные переводы приоритетнее. */
	public final Map<String, ItemEntry> byName = new LinkedHashMap<>();
	public final Map<String, ItemEntry> itemsByName = new LinkedHashMap<>();
	public final Map<String, ItemEntry> npcByName = new LinkedHashMap<>();
	public final Map<String, ItemEntry> mobByName = new LinkedHashMap<>();
	public final Map<String, ItemEntry> locationByName = new LinkedHashMap<>();
	/** Нормализованный английский стат -> русский. */
	public final Map<String, String> stats = new LinkedHashMap<>();
	/** Нормализованное название способности -> русский. */
	public final Map<String, String> abilities = new LinkedHashMap<>();
	/** Редкости/типы/UI-строки (если появятся в базе). */
	public final Map<String, String> uiStrings = new LinkedHashMap<>();
	/** Нормализованная английская строка lore -> русская (ручные lore-строки). */
	public final Map<String, String> loreLines = new LinkedHashMap<>();
	public final List<GlossaryTerm> glossary = new ArrayList<>();
	public final Map<String, String> vanillaAliases = new LinkedHashMap<>();
	public final List<PatternEntry> patterns = new ArrayList<>();
	/** Список KEEP-терминов, отсортированный по длине (для маскирования). */
	public List<String> keepTerms = new ArrayList<>();
	/** Ручные переводы терминов (способности, статы, глоссарий, ручные имена) для защиты при отправке в LLM. */
	public List<Map.Entry<String, String>> pretranslatedTerms = new ArrayList<>();
	/** Нормализованное английское имя термина -> русский перевод (для точных строк). */
	public final Map<String, String> pretranslatedExact = new LinkedHashMap<>();
	public final List<String> warnings = new ArrayList<>();

	public ItemEntry findItemByName(String name) {
		if (name == null || name.isBlank()) return null;
		return itemsByName.get(TextNormalizer.normalizeKey(name));
	}

	public ItemEntry findById(String id) {
		if (id == null || id.isBlank()) return null;
		ItemEntry e = byId.get(id);
		if (e == null) e = byId.get(id.toUpperCase(Locale.ROOT));
		return e;
	}

	public ItemEntry findEntity(String kind, String name) {
		String key = TextNormalizer.normalizeKey(name);
		Map<String, ItemEntry> map = switch (kind == null ? "" : kind.toLowerCase(Locale.ROOT)) {
			case "npc" -> npcByName;
			case "mob" -> mobByName;
			case "location" -> locationByName;
			default -> null;
		};
		if (map != null) {
			ItemEntry e = map.get(key);
			if (e != null) return e;
		}
		return byName.get(key);
	}

	public String lookupStat(String en) {
		return stats.get(TextNormalizer.normalizeKey(en));
	}

	public String lookupAbility(String raw) {
		String k = TextNormalizer.normalizeKey(raw);
		String v = abilities.get(k);
		if (v != null) return v;
		// «Ability: Name  RIGHT CLICK» и похожие заголовки: ищем самое длинное вхождение имени.
		for (Map.Entry<String, String> e : abilities.entrySet()) {
			if (!e.getKey().isEmpty() && k.contains(e.getKey())) return e.getValue();
		}
		return null;
	}

	public String lookupUi(String en) {
		return uiStrings.get(TextNormalizer.normalizeKey(en));
	}

	public String lookupLoreLine(String en) {
		return loreLines.get(TextNormalizer.normalizeKey(en));
	}

	public boolean isKeepTerm(String term) {
		String k = TextNormalizer.normalizeKey(term);
		for (GlossaryTerm t : glossary) {
			if (t.keep() && TextNormalizer.normalizeKey(t.termEn()).equals(k)) return true;
		}
		for (String keep : keepTerms) {
			if (TextNormalizer.normalizeKey(keep).equals(k)) return true;
		}
		return false;
	}

	/** Русский перевод, если строка целиком совпадает с ручным термином (не зависит от склонения). */
	public String lookupTermExact(String raw) {
		if (raw == null || raw.isBlank()) return null;
		return pretranslatedExact.get(TextNormalizer.normalizeKey(raw));
	}

	/**
	 * Найти в тексте ручные термины (статы, способности, глоссарий, названия предметов), которые LLM обязана использовать.
	 * Возвращает самые длинные совпадения; короткие вложенные термины не дублируются.
	 */
	public List<TermHint> findTermHints(String text) {
		if (text == null || text.isBlank() || pretranslatedTerms.isEmpty()) return List.of();
		String clean = TextNormalizer.clean(text).toLowerCase(Locale.ROOT);
		if (clean.isEmpty()) return List.of();
		boolean[] covered = new boolean[clean.length()];
		List<TermHint> out = new ArrayList<>();
		var seen = new java.util.HashSet<String>();
		for (Map.Entry<String, String> e : pretranslatedTerms) {
			String en = e.getKey();
			String ru = e.getValue();
			if (en == null || en.isEmpty() || ru == null || ru.isBlank()) continue;
			int from = 0;
			while (true) {
				int idx = clean.indexOf(en, from);
				if (idx < 0) break;
				from = idx + 1;
				int end = idx + en.length();
				if (idx > 0 && Character.isLetterOrDigit(clean.charAt(idx - 1))) continue;
				if (end < clean.length() && Character.isLetterOrDigit(clean.charAt(end))) continue;
				boolean overlap = false;
				for (int i = idx; i < end; i++) if (covered[i]) { overlap = true; break; }
				if (overlap) continue;
				for (int i = idx; i < end; i++) covered[i] = true;
				if (!ru.equalsIgnoreCase(en) && seen.add(en)) out.add(new TermHint(en, ru));
				break; // одного вхождения достаточно
			}
		}
		return out;
	}
}
