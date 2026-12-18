package ru.skytranslate.mc;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Особые правила для подсказок меню Loadouts Hypixel SkyBlock.
 *
 * <p>Иконка лоудаута («Hunting», «Fishing», …) — обычный предмет с именем, которое игрок задал сам.
 * Переводить это имя нельзя: ни через базу, ни через кэш, ни нейросетью. Отличительные строки
 * подсказки такой иконки: «Left-click to equip!», «HOTM: …»/«HOTF: …», «Selecting this loadout
 * applies…». У пункта «Rename Loadout» имя статическое (его переводим), а строка
 * «Current Name: Hunting» содержит пользовательское имя — переводим только подпись.</p>
 */
public final class LoadoutTooltip {
	private LoadoutTooltip() {}

	private static final Pattern LOADOUT_SCREEN = Pattern.compile("(?i)^\\s*(?:\\(\\d+/\\d+\\)\\s*)?loadouts?\\s*$");
	private static final Pattern HOT_HEADER = Pattern.compile("(?i)^hot[fm]\\s*:");
	private static final Pattern EQUIP_HINT = Pattern.compile("(?i)^(?:left-)?click to equip\\s*!?$");
	private static final Pattern COOLDOWN_HINT = Pattern.compile("(?i)^selecting this loadout applies\\b.*$");
	private static final Pattern CURRENT_NAME = Pattern.compile("(?i)^current name\\s*:\\s*(.*)$");
	private static final Pattern LOADOUT_NAME_LINE = Pattern.compile("(?i)^loadout\\s*:\\s*(.*)$");

	/** Заголовок экрана — меню Loadouts? Используется как дополнительный признак для иконок. */
	public static boolean isLoadoutScreen(String screenTitle) {
		return screenTitle != null && LOADOUT_SCREEN.matcher(screenTitle).find();
	}

	/**
	 * Похожа ли подсказка на иконку лоудаута с пользовательским именем.
	 * Проверяем строки лора (без первой строки-имени): маркеры HOTM/HOTF, «Selecting this loadout applies…»,
	 * «Left-click to equip!» (последний — при наличии любого другого маркера или заголовка экрана Loadouts).
	 */
	public static boolean isLoadoutIcon(String name, List<String> lorePlain) {
		return isLoadoutIcon(name, lorePlain, false);
	}

	/**
	 * @param onLoadoutScreen открыт экран «(N/M) Loadouts» — тогда «Left-click to equip!» уже достаточный признак.
	 */
	public static boolean isLoadoutIcon(String name, List<String> lorePlain, boolean onLoadoutScreen) {
		if (lorePlain == null || lorePlain.isEmpty()) return false;
		boolean hot = false;
		boolean cooldown = false;
		boolean equip = false;
		for (int i = 1; i < lorePlain.size(); i++) {
			String line = lorePlain.get(i);
			if (line == null) continue;
			String s = line.trim();
			if (s.isEmpty()) continue;
			if (HOT_HEADER.matcher(s).matches()) hot = true;
			if (COOLDOWN_HINT.matcher(s).matches()) cooldown = true;
			if (EQUIP_HINT.matcher(s).matches()) equip = true;
		}
		if (hot || cooldown) return true;
		// «Left-click to equip!» встречается и у других предметов, поэтому сам по себе не признак;
		// но на экране Loadouts или в комбинации с явными строками выбора/слотов лоудаута — признак.
		if (equip && onLoadoutScreen) return true;
		if (equip) {
			for (int i = 1; i < lorePlain.size(); i++) {
				String s = lorePlain.get(i) == null ? "" : lorePlain.get(i).trim();
				if (s.matches("(?i)^(?:armor|equipment|pet|power stone|tuning|hotm|hotf)\\s*:.*$")) return true;
			}
		}
		return false;
	}

	/**
	 * Строка лора с пользовательским именем лоудаута: «Current Name: Hunting» → «Текущее имя: Hunting».
	 * Возвращает {@code null}, если строка не относится к имени лоудаута.
	 */
	public static String protectedLoreLine(String plain) {
		if (plain == null) return null;
		String s = plain.trim();
		if (s.isEmpty()) return null;
		Matcher m = CURRENT_NAME.matcher(s);
		if (m.matches()) {
			String name = m.group(1) == null ? "" : m.group(1).trim();
			return name.isEmpty() ? "Текущее имя:" : "Текущее имя: " + name;
		}
		m = LOADOUT_NAME_LINE.matcher(s);
		if (m.matches()) {
			String name = m.group(1) == null ? "" : m.group(1).trim();
			return name.isEmpty() ? "Комплект:" : "Комплект: " + name;
		}
		return null;
	}

	/** Отладочная строка для логов. */
	public static String describe(String screenTitle, List<String> lorePlain) {
		return "screen=" + (screenTitle == null ? "" : screenTitle.toLowerCase(Locale.ROOT));
	}
}
