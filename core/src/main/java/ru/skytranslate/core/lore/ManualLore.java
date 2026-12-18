package ru.skytranslate.core.lore;

import ru.skytranslate.core.data.BaseData;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ручные переводы структурных строк тултипа без нейросети: статы, заголовки способностей,
 * стоимость/перезарядка, строка самоцветов, точные ручные lore-строки базы.
 *
 * <p>Содержимое (названия способностей, статы, предметы) берётся из базы; здесь только
 * грамматика/подписи интерфейса Hypixel. Уже переведённые строки не отправляются в LLM
 * и работают при выключенном нейросетевом переводе.</p>
 */
public final class ManualLore {
	private ManualLore() {}

	public enum Category { STATS, ABILITY, COST, GEMSTONES, LORE }

	public record Result(String text, Category category) { }

	private static final Pattern STAT_LINE = Pattern.compile("^([^A-Za-z]*)([A-Za-z][A-Za-z /'\\-]{1,42}):\\s*(.*)$");
	private static final Pattern ABILITY_HEADER = Pattern.compile(
			"^(Ability|Passive Ability|Item Ability)\\s*:\\s*(.+?)(?:\\s+(RIGHT[- ]?CLICK|LEFT[- ]?CLICK|SHIFT|SNEAK|CLICK))?\\s*$",
			Pattern.CASE_INSENSITIVE);
	/** Заголовки бонусов с количеством частей: «Tiered Bonus: X (0/4)», «Full Set Bonus: Y (2/4)», без счётчика. */
	private static final Pattern BONUS_HEADER = Pattern.compile(
			"^((?:Full Set Bonus|Tiered Bonus|2-Piece Set Bonus|Set Bonus|Piece Bonus|Extra Bonus|Everburning Bonus|Spirit Ability))\\s*:\\s*(.+?)(?:\\s*\\((\\d+)\\s*/\\s*(\\d+)\\))?\\s*$",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern COUNT_SUFFIX = Pattern.compile("\\s*\\(\\d+\\s*/\\s*\\d+\\)\\s*$");
	private static final Pattern COST_LINE = Pattern.compile(
			"^([^A-Za-z]*)(Mana Cost|Soulflow Cost|Health Cost|Cooldown|Overload)\\s*:\\s*(.*)$",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern GEMSTONES = Pattern.compile("^Gemstones\\s*:\\s*(.*)$", Pattern.CASE_INSENSITIVE);

	private static final Map<String, String> ABILITY_PREFIX = new LinkedHashMap<>();
	private static final Map<String, String> KEY_RU = new LinkedHashMap<>();
	private static final Map<String, String> COST_LABEL = new LinkedHashMap<>();

	static {
		ABILITY_PREFIX.put("ability", "Способность");
		ABILITY_PREFIX.put("passive ability", "Пассивная способность");
		ABILITY_PREFIX.put("item ability", "Способность предмета");
		KEY_RU.put("right click", "ПКМ");
		KEY_RU.put("rightclick", "ПКМ");
		KEY_RU.put("left click", "ЛКМ");
		KEY_RU.put("leftclick", "ЛКМ");
		KEY_RU.put("shift", "Shift");
		KEY_RU.put("sneak", "Присед");
		KEY_RU.put("click", "Клик");
		COST_LABEL.put("mana cost", "Затраты маны");
		COST_LABEL.put("soulflow cost", "Затраты эфира");
		COST_LABEL.put("health cost", "Затраты здоровья");
		COST_LABEL.put("cooldown", "Перезарядка");
		COST_LABEL.put("overload", "Перегрузка");
	}

	/**
	 * Попытаться перевести строку вручную. {@code null} — ручного перевода нет, нужна база/кэш/LLM.
	 */
	public static Result translate(BaseData base, String plain, boolean abilityContext) {
		if (base == null || plain == null) return null;
		String s = plain.trim();
		if (s.isEmpty()) return null;
		try {
			// 1. Строка самоцветов: подпись + иконки/слоты как есть.
			Matcher gm = GEMSTONES.matcher(s);
			if (gm.matches()) {
				String rest = gm.group(1) == null ? "" : gm.group(1).trim();
				String out = rest.isEmpty() ? "Самоцветы:" : "Самоцветы: " + rest;
				return out.equals(s) ? null : new Result(out, Category.GEMSTONES);
			}
			// 2. Полное совпадение с названием/заголовком способности из базы («Soulcry», «Pack Mentality»,
			//    «Full Set Bonus: ... (0/4)» и т.п.).
			String whole = base.lookupAbilityExact(s);
			if (whole != null && !whole.isBlank() && !whole.equalsIgnoreCase(s)) {
				return new Result(whole, Category.ABILITY);
			}
			// 2b. Бонусы комплектов: база хранит «(0/N)», а в тултипе число надетых частей меняется.
			//     «Tiered Bonus: X (2/4)» → «Ступенчатый бонус: … (2/4)» без нейросети.
			Matcher bm = BONUS_HEADER.matcher(s);
			if (bm.matches()) {
				String prefix = bm.group(1);
				String core = bm.group(2) == null ? "" : bm.group(2).trim();
				String cur = bm.group(3);
				String total = bm.group(4);
				String baseKey = cur == null ? prefix + ": " + core : prefix + ": " + core + " (0/" + total + ")";
				String ru = base.lookupAbilityExact(baseKey);
				if (ru == null && cur != null) ru = base.lookupAbilityExact(prefix + ": " + core);
				if (ru != null && !ru.isBlank()) {
					String out = ru;
					if (cur != null) {
						String cnt = "(" + cur + "/" + total + ")";
						if (COUNT_SUFFIX.matcher(ru).find()) out = COUNT_SUFFIX.matcher(ru).replaceFirst(Matcher.quoteReplacement(" " + cnt));
						else out = ru + " " + cnt;
					}
					return out.equals(s) ? null : new Result(out, Category.ABILITY);
				}
			}
			// 3. Заголовок «Ability: <название> [RIGHT CLICK]»: имя из базы + русская грамматика/клавиша.
			Matcher am = ABILITY_HEADER.matcher(s);
			if (am.matches()) {
				String prefix = ABILITY_PREFIX.getOrDefault(am.group(1).toLowerCase(Locale.ROOT), "Способность");
				String name = am.group(2) == null ? "" : am.group(2).trim();
				String key = am.group(3) == null ? "" : am.group(3).trim();
				String ru = base.lookupAbilityExact(name);
				if (ru == null && !key.isEmpty()) {
					// Название способности может само содержать ключ (редкий случай) — пробуем без хвоста.
					ru = base.lookupAbilityExact(name + " " + key);
				}
				if (ru != null && !ru.isBlank()) {
					String out = prefix + ": " + ru + (key.isEmpty() ? "" : " " + keyRu(key));
					return out.equals(s) ? null : new Result(out, Category.ABILITY);
				}
			}
			// 4. Стоимость/перезарядка способности: подпись + значение (числа/иконки/«4s» → «4 с»).
			Matcher cm = COST_LINE.matcher(s);
			if (cm.matches()) {
				String prefix = cm.group(1) == null ? "" : cm.group(1);
				String label = cm.group(2) == null ? "" : cm.group(2).trim().toLowerCase(Locale.ROOT);
				String ru = COST_LABEL.get(label);
				if (ru != null) {
					String rawValue = cm.group(3) == null ? "" : cm.group(3).trim();
					String value = formatCostValue(label, rawValue);
					// Если после форматирования в значении остались английские слова («Cooldown: 2s
					// (per Bloodfrenzy)» → «2 с (per Bloodfrenzy)»), ручная подстановка дала бы смешанную
					// строку — отдаём её базе/кэшу/нейросети целиком.
					if (value.matches(".*[A-Za-z].*")) return null;
					String out = prefix + ru + (value.isEmpty() ? ":" : ": " + value);
					return out.equals(s) ? null : new Result(out, Category.COST);
				}
			}
			// 5. Стат: «Damage: +325 (+20)», «Strength: +195 (+20) (+75)» и т.п.
			Matcher sm = STAT_LINE.matcher(s);
			if (sm.matches()) {
				String prefix = sm.group(1) == null ? "" : sm.group(1);
				String label = sm.group(2) == null ? "" : sm.group(2).trim();
				String ru = base.lookupStat(label);
				if (ru != null && !ru.isBlank()) {
					String val = sm.group(3) == null ? "" : sm.group(3).trim();
					String out = prefix + ru + (val.isEmpty() ? ":" : ": " + val);
					return out.equals(s) ? null : new Result(out, Category.STATS);
				}
			}
			// 6. Точная ручная lore-строка из базы (если появится в CSV).
			String lore = base.lookupLoreLine(s);
			if (lore != null && !lore.isBlank() && !lore.equalsIgnoreCase(s)) {
				return new Result(lore, Category.LORE);
			}
		} catch (Throwable ignored) { }
		return null;
	}

	private static String keyRu(String key) {
		String k = key.toLowerCase(Locale.ROOT).replace("  ", " ").trim();
		return KEY_RU.getOrDefault(k, key);
	}

	/** «Cooldown: 4s» → «Перезарядка: 4 с»; иконки/числа и прочее значение сохраняем. */
	private static String formatCostValue(String label, String value) {
		if (value.isEmpty()) return "";
		if (label.equals("cooldown")) {
			Matcher m = Pattern.compile("^(\\d+(?:[.,]\\d+)?)s(?=$|[\\s\\ue000-\\uf8ff])").matcher(value);
			if (m.find()) return value.substring(0, m.start()) + m.group(1) + " с" + value.substring(m.end());
		}
		return value;
	}
}
