package ru.skytranslate.core.data;

import ru.skytranslate.core.text.TermHint;
import ru.skytranslate.core.text.TextNormalizer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
	private List<GlossaryTerm> glossaryBase = null;
	/** Пользовательские перекрытия терминов (normalized en -> ru); база stats/abilities не изменяется. */
	private final Map<String, String> userTermOverrides = new LinkedHashMap<>();
	public final Map<String, String> vanillaAliases = new LinkedHashMap<>();
	/** Английское название ванильного предмета/моба (normalized) -> русское из языковых файлов игры. */
	public final Map<String, String> vanillaNames = new LinkedHashMap<>();
	public final List<PatternEntry> patterns = new ArrayList<>();
	/** Список KEEP-терминов, отсортированный по длине (для маскирования). */
	public List<String> keepTerms = new ArrayList<>();
	/** Ручные переводы терминов (способности, статы, глоссарий, ручные имена) для защиты при отправке в LLM. */
	public List<Map.Entry<String, String>> pretranslatedTerms = new ArrayList<>();
	/** Нормализованное английское имя термина -> русский перевод (для точных строк). */
	public final Map<String, String> pretranslatedExact = new LinkedHashMap<>();
	/** Безопасные термины для предперевода внутри английских строк: без цифр/иконок, длинные или многословные. */
	public List<Map.Entry<String, String>> pretranslateTerms = new ArrayList<>();
	public final List<String> warnings = new ArrayList<>();

	/** Частые названия локаций SkyBlock, даже если отдельного CSV локаций пока нет в базе. */
	private static final Set<String> KNOWN_LOCATIONS = Set.of(
			"private island", "garden", "hub", "the hub", "skyblock hub", "main lobby", "lobby",
			"crimson isle", "crimson island", "crystal hollows", "dwarven mines", "the end", "end",
			"spider's den", "spiders den", "gold mine", "deep caverns", "barn", "mushroom desert",
			"the park", "park", "jerry's workshop", "jerrys workshop", "rift", "the rift", "galatea",
			"backwater bayou", "bayou", "lotus atoll", "torrhus canyon", "dungeon hub", "catacombs",
			"the catacombs", "kuudra", "golemforge", "golemheart mine", "coal mine", "golden mines",
			"forge", "village", "bazaar", "auction house", "sirius shack", "wizard tower", "tavern",
			"farm", "cocoa bean farm", "nether wart farm", "pumpkin farm", "sugar cane farm",
			"colosseum", "wilderness", "ruins", "howling cave", "dragons nest", "obsidian sanctuary",
			"gunpowder mines", "lapis quarry", "pigmen's den", "slimehill", "diamond reserve",
			"royal mines", "mountain", "birch park", "spruce woods", "dark thicket", "jungle island",
			"savanna", "desert", "tundra", "cave", "island", "your island", "coop island");

	/**
	 * Похоже ли строка на название локации (для группы «Названия локаций»): точное имя из базы/известного
	 * списка, «⏣ Garden», «Area: Garden», «Location: Private Island» и т.п.
	 */
	public boolean isLocationLine(String raw) {
		try {
			String clean = TextNormalizer.clean(raw == null ? "" : raw).trim();
			if (clean.isEmpty()) return false;
			if (checkLocation(clean)) return true;
			// «Area: Garden», «Location: Garden», «Island: Garden»
			java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)^(?:area|location|island|zone)\\s*:\\s*(.+)$").matcher(clean);
			if (m.matches() && checkLocation(m.group(1).trim())) return true;
			// Убираем иконки/эмодзи по краям: «⏣ Garden», «✦ The Rift ✦»
			String core = clean.replaceAll("^[^\\p{L}\\p{N}]+", "").replaceAll("[^\\p{L}\\p{N}]+$", "").trim();
			if (!core.equals(clean) && checkLocation(core)) return true;
			// «Garden — ...» / «Garden (Coop)»
			int sep = indexOfSeparator(core);
			if (sep > 0) {
				String head = core.substring(0, sep).trim();
				if (checkLocation(head)) return true;
			}
			return false;
		} catch (Throwable t) {
			return false;
		}
	}

	private boolean checkLocation(String s) {
		if (s == null) return false;
		String key = TextNormalizer.normalizeKey(s);
		if (key.isEmpty()) return false;
		if (locationByName.containsKey(key)) return true;
		String plain = s.toLowerCase(Locale.ROOT).trim();
		if (KNOWN_LOCATIONS.contains(plain)) return true;
		return KNOWN_LOCATIONS.contains(key);
	}

	private static int indexOfSeparator(String s) {
		int best = -1;
		for (String sep : new String[]{" — ", " - ", " (", ":"}) {
			int i = s.indexOf(sep);
			if (i > 0 && (best < 0 || i < best)) best = i;
		}
		return best;
	}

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

	/**
	 * Базовые подписи статов, которых нет в CSV (грамматика/UI, не контент предметов):
	 * «Damage» — обязательный стат оружия, поэтому он должен работать и без нейросети.
	 */
	private static final Map<String, String> EXTRA_STATS = Map.of(
			"damage", "Урон"
	);

	/** Все характеристики (база + резервные + пользовательские перекрытия статов) для склонения по контексту. */
	public List<Map.Entry<String, String>> statTerms() {
		Map<String, String> m = new LinkedHashMap<>();
		for (Map.Entry<String, String> e : stats.entrySet()) m.put(e.getKey(), e.getValue());
		for (Map.Entry<String, String> e : EXTRA_STATS.entrySet()) m.putIfAbsent(e.getKey(), e.getValue());
		for (Map.Entry<String, String> e : userTermOverrides.entrySet()) if (m.containsKey(e.getKey())) m.put(e.getKey(), e.getValue());
		return new ArrayList<>(m.entrySet());
	}

	/** Является ли нормализованный английский термин характеристикой (статом). */
	public boolean isStatTerm(String en) {
		if (en == null || en.isBlank()) return false;
		String k = TextNormalizer.normalizeKey(en);
		return stats.containsKey(k) || EXTRA_STATS.containsKey(k);
	}

	public String lookupStat(String en) {
		String k = TextNormalizer.normalizeKey(en);
		String u = userTermOverrides.get(k);
		if (u != null) return u;
		String v = stats.get(k);
		return v != null ? v : EXTRA_STATS.get(k);
	}

	/** Точное совпадение строки с названием способности (без поиска подстроки). */
	public String lookupAbilityExact(String raw) {
		String k = TextNormalizer.normalizeKey(raw);
		if (k.isEmpty()) return null;
		String u = userTermOverrides.get(k);
		if (u != null) return u;
		return abilities.get(k);
	}

	public String lookupAbility(String raw) {
		String k = TextNormalizer.normalizeKey(raw);
		String u = userTermOverrides.get(k);
		if (u != null) return u;
		String v = abilities.get(k);
		if (v != null) return v;
		// «Ability: Name  RIGHT CLICK» и похожие заголовки: ищем самое длинное вхождение имени.
		String best = null;
		int bestLen = 0;
		for (Map.Entry<String, String> e : abilities.entrySet()) {
			if (!e.getKey().isEmpty() && k.contains(e.getKey()) && e.getKey().length() > bestLen) { best = e.getValue(); bestLen = e.getKey().length(); }
		}
		for (Map.Entry<String, String> e : userTermOverrides.entrySet()) {
			if (!e.getKey().isEmpty() && k.contains(e.getKey()) && e.getKey().length() > bestLen) { best = e.getValue(); bestLen = e.getKey().length(); }
		}
		return best;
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

	/**
	 * Наложить пользовательский слой глоссария поверх базы (без изменения CSV).
	 * Пользовательский термин перекрывает одноимённый базовый, влияет на точные строки, подсказки терминов,
	 * KEEP-маскирование и ручные статы/способности. Вызывать после загрузки базы и после каждого изменения.
	 */
	public void applyUserGlossary(java.util.List<UserGlossaryTerm> userTerms) {
		if (glossaryBase == null) glossaryBase = new ArrayList<>(glossary);
		glossary.clear();
		glossary.addAll(glossaryBase);
		userTermOverrides.clear();
		if (userTerms == null || userTerms.isEmpty()) {
			rebuildTermIndex();
			return;
		}
		java.util.Map<String, UserGlossaryTerm> overrides = new LinkedHashMap<>();
		for (UserGlossaryTerm t : userTerms) {
			if (t == null || t.termEn() == null || t.termEn().isBlank()) continue;
			overrides.put(TextNormalizer.normalizeKey(t.termEn()), t);
		}
		if (overrides.isEmpty()) { rebuildTermIndex(); return; }
		glossary.removeIf(g -> g != null && overrides.containsKey(TextNormalizer.normalizeKey(g.termEn())));
		for (UserGlossaryTerm u : overrides.values()) {
			glossary.add(new GlossaryTerm(u.termEn(), u.termRu(), "USER", u.keep(), u.notes()));
			String k = TextNormalizer.normalizeKey(u.termEn());
			if (!u.keep() && !u.termRu().isBlank()) userTermOverrides.put(k, u.termRu());
		}
		glossary.sort(java.util.Comparator.comparing(t -> t.termEn() == null ? "" : t.termEn().toLowerCase(Locale.ROOT)));
		rebuildTermIndex();
	}

	/** Пересобрать keepTerms/pretranslatedTerms/pretranslatedExact из текущего глоссария, статов, способностей и ручных имён. */
	public void rebuildTermIndex() {
		List<String> keep = new ArrayList<>();
		for (GlossaryTerm t : glossary) {
			if (t.keep() && t.termEn() != null && !t.termEn().isBlank()) keep.add(t.termEn());
		}
		keep.sort(java.util.Comparator.comparingInt(String::length).reversed());
		keepTerms = keep;
		Map<String, String> pre = new java.util.HashMap<>();
		for (Map.Entry<String, String> e : abilities.entrySet()) {
			if (e.getKey().length() >= 3 && e.getValue() != null && !e.getValue().isBlank()) pre.putIfAbsent(e.getKey(), e.getValue());
		}
		for (Map.Entry<String, String> e : stats.entrySet()) {
			if (e.getKey().length() >= 3 && e.getValue() != null && !e.getValue().isBlank()) pre.putIfAbsent(e.getKey(), e.getValue());
		}
		for (Map.Entry<String, String> e : EXTRA_STATS.entrySet()) {
			if (e.getValue() != null && !e.getValue().isBlank()) pre.putIfAbsent(e.getKey(), e.getValue());
		}
		for (GlossaryTerm t : glossary) {
			if (t.keep() || t.termEn() == null || t.termRu() == null || t.termRu().isBlank()) continue;
			String st = t.status() == null ? "" : t.status().trim().toUpperCase(Locale.ROOT);
			if (!(st.equals("APPROVED") || st.equals("MANUAL") || st.equals("USER") || st.isEmpty())) continue;
			String k = TextNormalizer.normalizeKey(t.termEn());
			if (k.length() >= 3) pre.putIfAbsent(k, t.termRu());
		}
		for (ItemEntry e : byName.values()) {
			if (e.isNameManual() && e.ruName != null && !e.ruName.isBlank()) {
				String k = TextNormalizer.normalizeKey(e.nameEn);
				if (k.length() >= 4) pre.putIfAbsent(k, e.ruName);
			}
		}
		// Пользовательские термины — последними, чтобы перекрывать базовые, статы/способности и ручные имена.
		for (Map.Entry<String, String> e : userTermOverrides.entrySet()) {
			if (e.getKey().length() >= 2 && e.getValue() != null && !e.getValue().isBlank()) pre.put(e.getKey(), e.getValue());
		}
		List<Map.Entry<String, String>> preList = new ArrayList<>(pre.entrySet());
		preList.sort((a, b) -> {
			int c = Integer.compare(b.getKey().length(), a.getKey().length());
			return c != 0 ? c : a.getKey().compareTo(b.getKey());
		});
		pretranslatedTerms = preList;
		pretranslatedExact.clear();
		pretranslatedExact.putAll(pre);
		// Кандидаты для предперевода внутри английских строк: только безопасные ASCII-термины без цифр/иконок,
		// достаточно длинные или многословные. Остальные (короткие общие слова, бренды, фразы с числами)
		// остаются обычными подсказками TermHint.
		List<Map.Entry<String, String>> pt = new ArrayList<>();
		for (Map.Entry<String, String> e : preList) {
			String en = e.getKey();
			String ru = e.getValue();
			if (en == null || ru == null || ru.isBlank() || en.equalsIgnoreCase(ru)) continue;
			if (!en.matches("[a-z][a-z '&\\-/,.:!?()]*")) continue;
			if (en.length() < 6 && en.indexOf(' ') < 0) continue;
			if (ru.indexOf('⟦') >= 0 || ru.indexOf('§') >= 0) continue;
			pt.add(e);
		}
		pretranslateTerms = pt;
	}

	public String lookupVanilla(String en) {
		if (en == null || en.isBlank()) return null;
		return vanillaNames.get(TextNormalizer.normalizeKey(en));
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
				// Не считаем термином кусок команды или URL: /stats, https://...
				int tokStart = idx;
				while (tokStart > 0 && !Character.isWhitespace(clean.charAt(tokStart - 1))) tokStart--;
				int tokEnd = idx + en.length();
				while (tokEnd < clean.length() && !Character.isWhitespace(clean.charAt(tokEnd))) tokEnd++;
				String token = clean.substring(tokStart, tokEnd);
				if (token.startsWith("/") || token.contains("://") || token.startsWith("www.")) continue;
				int end = idx + en.length();
				if (idx > 0 && Character.isLetterOrDigit(clean.charAt(idx - 1))) continue;
				// Разрешаем простые английские окончания: Dragons, Bosses, Kuudra's — только для терминов длиной >= 5,
				// иначе "End" ложно ловит "Ends in:" и заставляет LLM писать «Край» вместо «Завершится».
				int realEnd = end;
				if (en.length() >= 5) {
					if (clean.startsWith("'s", realEnd)) realEnd += 2;
					else if (clean.startsWith("es", realEnd) && (realEnd + 2 == clean.length() || !Character.isLetterOrDigit(clean.charAt(realEnd + 2)))) realEnd += 2;
					else if (clean.startsWith("s", realEnd) && (realEnd + 1 == clean.length() || !Character.isLetterOrDigit(clean.charAt(realEnd + 1)))) realEnd += 1;
				}
				if (realEnd == end && end < clean.length() && Character.isLetterOrDigit(clean.charAt(end))) continue;
				end = realEnd;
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
