package ru.skytranslate.core.data;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ru.skytranslate.core.text.TextNormalizer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Импорт CSV-базы владельца в память. Не зависит от Minecraft. */
public final class BaseLoader {
	private BaseLoader() {}

	/** Загрузить базу из каталога (items_by_category/... + glossary_draft.csv + manifest.json). */
	public static BaseData loadDirectory(Path dataDir) {
		Map<String, byte[]> files = new TreeMap<>();
		String version = "";
		int format = 1;
		Path manifest = dataDir.resolve("manifest.json");
		if (Files.exists(manifest)) {
			try {
				JsonObject o = JsonParser.parseString(Files.readString(manifest, StandardCharsets.UTF_8)).getAsJsonObject();
				if (o.has("data_version")) version = o.get("data_version").getAsString();
				if (o.has("format_version")) format = o.get("format_version").getAsInt();
			} catch (Exception ignored) { }
		}
		Path items = dataDir.resolve("items_by_category");
		if (Files.isDirectory(items)) {
			try (var s = Files.list(items)) {
				s.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv"))
						.sorted(Comparator.comparing(p -> p.getFileName().toString()))
						.forEach(p -> {
							try { files.put("items_by_category/" + p.getFileName(), Files.readAllBytes(p)); }
							catch (IOException ignored) { }
						});
			} catch (IOException ignored) { }
		}
		for (String extra : new String[]{"glossary_draft.csv", "glossary.csv", "vanilla_aliases.csv"}) {
			Path p = dataDir.resolve(extra);
			if (Files.isRegularFile(p)) {
				try { files.put(extra, Files.readAllBytes(p)); } catch (IOException ignored) { }
			}
		}
		BaseData data = load(files);
		if (version.isEmpty()) version = data.dataVersion;
		data.dataVersion = version;
		data.formatVersion = format;
		return data;
	}

	/** Загрузить из набора «относительный путь -> байты CSV». */
	public static BaseData load(Map<String, byte[]> files) {
		BaseData data = new BaseData();
		// Сортируем по имени файла: при дублях побеждает более ранний файл, MANUAL важнее REVIEW.
		List<String> names = new ArrayList<>(files.keySet());
		names.sort(Comparator.comparing(s -> s.substring(s.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT)));
		for (String name : names) {
			String base = name.substring(name.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
			if (base.equals("manifest.json") || base.equals("index.txt")) continue;
			try {
				CsvReader.Table t = CsvReader.read(files.get(name));
				if (t.header.length == 0) continue;
				if (base.startsWith("glossary")) loadGlossary(data, t, name);
				else if (base.startsWith("skyblock_stats")) loadStats(data, t, name);
				else if (base.startsWith("ability_names")) loadAbilities(data, t, name);
				else if (base.startsWith("vanilla_aliases")) loadAliases(data, t, name);
				else if (base.startsWith("ui")) loadUi(data, t, name);
				else if (base.startsWith("patterns")) loadPatterns(data, t, name);
				else if (base.startsWith("lore")) loadLoreFile(data, t, name);
				else {
					String kind = null;
					if (base.startsWith("npcs")) kind = "npc";
					else if (base.startsWith("mobs-") || base.startsWith("sea-creatures") || base.startsWith("mobs_")) kind = "mob";
					else if (base.startsWith("locations")) kind = "location";
					loadItems(data, t, name, kind);
				}
			} catch (Exception e) {
				data.warnings.add("Не удалось прочитать " + name + ": " + e.getMessage());
			}
		}
		finish(data);
		return data;
	}

	private static void finish(BaseData data) {
		List<String> keep = new ArrayList<>();
		for (GlossaryTerm t : data.glossary) {
			if (!t.keep()) continue;
			if (t.termEn() != null && !t.termEn().isBlank()) keep.add(t.termEn());
		}
		// Длинные термины раньше коротких, чтобы «SkyBlock» не разрезал «SkyBlock Wiki».
		keep.sort(Comparator.comparingInt(String::length).reversed());
		data.keepTerms = keep;
		// Ручные переводы терминов: LLM не должен переводить их заново и иначе.
		Map<String, String> pre = new HashMap<>();
		// Способности (657 ручных) и статы (93 ручных).
		for (Map.Entry<String, String> e : data.abilities.entrySet()) {
			if (e.getKey().length() >= 3 && e.getValue() != null && !e.getValue().isBlank()) pre.putIfAbsent(e.getKey(), e.getValue());
		}
		for (Map.Entry<String, String> e : data.stats.entrySet()) {
			if (e.getKey().length() >= 3 && e.getValue() != null && !e.getValue().isBlank()) pre.putIfAbsent(e.getKey(), e.getValue());
		}
		// Подтверждённые термины глоссария.
		for (GlossaryTerm t : data.glossary) {
			if (t.keep() || t.termEn() == null || t.termRu() == null || t.termRu().isBlank()) continue;
			String st = t.status() == null ? "" : t.status().trim().toUpperCase(Locale.ROOT);
			if (!(st.equals("APPROVED") || st.equals("MANUAL") || st.isEmpty())) continue;
			String k = TextNormalizer.normalizeKey(t.termEn());
			if (k.length() >= 3) pre.putIfAbsent(k, t.termRu());
		}
		// Ручные названия предметов/NPC/мобов.
		for (ItemEntry e : data.byName.values()) {
			if (e.isNameManual() && e.ruName != null && !e.ruName.isBlank()) {
				String k = TextNormalizer.normalizeKey(e.nameEn);
				if (k.length() >= 4) pre.putIfAbsent(k, e.ruName);
			}
		}
		List<Map.Entry<String, String>> preList = new ArrayList<>(pre.entrySet());
		preList.sort((a, b) -> {
			int c = Integer.compare(b.getKey().length(), a.getKey().length());
			return c != 0 ? c : a.getKey().compareTo(b.getKey());
		});
		data.pretranslatedTerms = preList;
		data.pretranslatedExact.putAll(pre);
		// Индекс предперевода (термины без цифр/иконок) для подстановки в английские строки до LLM.
		data.rebuildTermIndex();
	}

	private static String get(CsvReader.Table t, String[] row, String... names) {
		return t.get(row, t.col(names));
	}

	private static ItemEntry readItem(CsvReader.Table t, String[] row, String file, String forcedKind) {
		String id = get(t, row, "id", "internalname", "skyblock_id", "item_id");
		String baseId = get(t, row, "base_id", "baseid");
		String nameEn = get(t, row, "name_en", "en", "name", "english");
		if (nameEn.isEmpty() && !id.isEmpty()) nameEn = id;
		String ruName = get(t, row, "ru_name", "ru", "name_ru", "russian", "translation", "target");
		String kind = forcedKind != null ? forcedKind : get(t, row, "kind");
		if (kind.isEmpty()) kind = "item";
		String category = get(t, row, "category");
		String itemId = get(t, row, "itemid", "item_id");
		String gender = get(t, row, "gender", "ru_gender", "род");
		String loreEn = get(t, row, "lore_en", "lore");
		String ruLore = get(t, row, "ru_lore", "lore_ru", "lore_ru_name");
		String rawNameStatus = get(t, row, "name_status", "status");
		String rawLoreStatus = get(t, row, "lore_status");
		TranslationStatus nameStatus = statusFor(rawNameStatus, ruName);
		TranslationStatus loreStatus = statusFor(rawLoreStatus, ruLore);
		return new ItemEntry(id, baseId, nameEn, ruName, kind, category, itemId, file, gender,
				loreEn, ruLore, nameStatus, loreStatus, file);
	}

	/** Пустой ru = TODO; непустой ru с пустым/нейтральным статусом = MANUAL; REVIEW/KEEP сохраняются. */
	private static TranslationStatus statusFor(String raw, String ru) {
		TranslationStatus s = TranslationStatus.parse(raw);
		boolean hasRu = ru != null && !ru.isBlank();
		if (!hasRu) {
			if (s == TranslationStatus.KEEP) return TranslationStatus.KEEP;
			if (s == TranslationStatus.REVIEW) return TranslationStatus.REVIEW;
			return TranslationStatus.TODO;
		}
		if (s == TranslationStatus.KEEP || s == TranslationStatus.REVIEW || s == TranslationStatus.AUTO) return s;
		// MANUAL, TRANSLATED, APPROVED, пусто, TODO с заполненным ru: считаем ручным переводом,
		// чтобы данные владельца никогда не терялись из-за незнакомой метки статуса.
		return TranslationStatus.MANUAL;
	}

	private static int score(ItemEntry e) {
		int s = 0;
		if (e.isNameManual()) s += 100;
		else if (e.isNameReview()) s += 50;
		else if (e.isNameKeep()) s += 10;
		if (e.isLoreManual()) s += 10;
		else if (e.isLoreReview()) s += 5;
		return s;
	}

	private static void loadItems(BaseData data, CsvReader.Table t, String file, String forcedKind) {
		for (String[] row : t.rows) {
			ItemEntry e = readItem(t, row, file, forcedKind);
			if (e.nameEn.isBlank()) continue;
			String keyName = TextNormalizer.normalizeKey(e.nameEn);
			String kind = e.kind.toLowerCase(Locale.ROOT);
			// ID
			for (String id : new String[]{e.id, e.baseId}) {
				if (id == null || id.isBlank()) continue;
				ItemEntry old = data.byId.get(id);
				if (old == null || score(e) > score(old)) data.byId.put(id, e);
			}
			// Имя
			ItemEntry oldName = data.byName.get(keyName);
			if (oldName == null || score(e) > score(oldName)) data.byName.put(keyName, e);
			if (kind.equals("npc")) {
				ItemEntry old = data.npcByName.get(keyName);
				if (old == null || score(e) > score(old)) data.npcByName.put(keyName, e);
			} else if (kind.equals("mob")) {
				ItemEntry old = data.mobByName.get(keyName);
				if (old == null || score(e) > score(old)) data.mobByName.put(keyName, e);
			} else if (kind.equals("location")) {
				ItemEntry old = data.locationByName.get(keyName);
				if (old == null || score(e) > score(old)) data.locationByName.put(keyName, e);
			} else {
				ItemEntry old = data.itemsByName.get(keyName);
				if (old == null || score(e) > score(old)) data.itemsByName.put(keyName, e);
			}
			// Ручные построчные lore-пары
			if (!e.loreEn.isBlank() && !e.ruLore.isBlank()) {
				String[] en = e.loreEn.split("\\R", -1);
				String[] ru = e.ruLore.split("\\R", -1);
				if (en.length == ru.length) {
					for (int i = 0; i < en.length; i++) {
						String k = TextNormalizer.normalizeKey(en[i]);
						if (!k.isEmpty() && !ru[i].isBlank()) data.loreLines.putIfAbsent(k, ru[i].trim());
					}
				}
			}
		}
	}

	private static void loadStats(BaseData data, CsvReader.Table t, String file) {
		for (String[] row : t.rows) {
			String en = get(t, row, "english", "en", "name_en", "name");
			String ru = get(t, row, "russian", "ru", "ru_name");
			if (en.isBlank() || ru.isBlank()) continue;
			String k = TextNormalizer.normalizeKey(en);
			data.stats.putIfAbsent(k, ru);
			// alt_russian может содержать альтернативные формы через ; или ,
		}
	}

	private static void loadAbilities(BaseData data, CsvReader.Table t, String file) {
		for (String[] row : t.rows) {
			String en = get(t, row, "name_en", "en", "name", "english");
			String ru = get(t, row, "ru_name", "ru", "russian", "translation");
			if (en.isBlank() || ru.isBlank()) continue;
			data.abilities.putIfAbsent(TextNormalizer.normalizeKey(en), ru);
		}
	}

	private static void loadGlossary(BaseData data, CsvReader.Table t, String file) {
		for (String[] row : t.rows) {
			String en = get(t, row, "term_en", "en", "name_en", "term");
			String ru = get(t, row, "term_ru", "ru", "translation");
			String status = get(t, row, "status", "action");
			String notes = get(t, row, "notes", "note", "comment");
			String variants = get(t, row, "variants");
			if (en.isBlank()) continue;
			boolean keep = ru.isBlank() || ru.equalsIgnoreCase(en)
					|| notes.toLowerCase(Locale.ROOT).contains("не переводим")
					|| notes.toLowerCase(Locale.ROOT).contains("не переводить")
					|| notes.toLowerCase(Locale.ROOT).contains("keep")
					|| status.equalsIgnoreCase("KEEP");
			GlossaryTerm term = new GlossaryTerm(en, ru, status, keep, notes);
			data.glossary.add(term);
			if (keep && !variants.isBlank()) {
				for (String v : variants.split("[;,|]")) {
					// варианты не добавляем в keepTerms отдельно; основной термин уже защищён
				}
			}
		}
	}

	private static void loadAliases(BaseData data, CsvReader.Table t, String file) {
		for (String[] row : t.rows) {
			String en = get(t, row, "en", "name_en", "name", "old");
			String key = get(t, row, "key", "translation_key", "vanilla_key");
			if (!en.isBlank() && !key.isBlank()) data.vanillaAliases.put(TextNormalizer.normalizeKey(en), key);
		}
	}

	private static void loadUi(BaseData data, CsvReader.Table t, String file) {
		for (String[] row : t.rows) {
			String en = get(t, row, "pattern_en", "en", "name_en", "key_en", "name");
			String ru = get(t, row, "ru", "ru_name", "translation", "pattern_ru");
			if (!en.isBlank() && !ru.isBlank()) data.uiStrings.putIfAbsent(TextNormalizer.normalizeKey(en), ru);
		}
	}

	private static void loadPatterns(BaseData data, CsvReader.Table t, String file) {
		for (String[] row : t.rows) {
			String en = get(t, row, "en", "pattern_en", "name_en");
			String ru = get(t, row, "ru", "pattern_ru");
			String m = get(t, row, "m", "м");
			String f = get(t, row, "f", "ж");
			String n = get(t, row, "n", "ср");
			String pl = get(t, row, "pl", "мн");
			String kind = get(t, row, "kind");
			if (!en.isBlank() && (!ru.isBlank() || !m.isBlank() || !f.isBlank() || !n.isBlank() || !pl.isBlank())) {
				data.patterns.add(new PatternEntry(en, ru, m, f, n, pl, kind, file));
			}
		}
	}

	private static void loadLoreFile(BaseData data, CsvReader.Table t, String file) {
		for (String[] row : t.rows) {
			String en = get(t, row, "en", "lore_en", "pattern_en", "source");
			String ru = get(t, row, "ru", "ru_lore", "translation");
			if (!en.isBlank() && !ru.isBlank()) data.loreLines.putIfAbsent(TextNormalizer.normalizeKey(en), ru);
		}
	}
}
