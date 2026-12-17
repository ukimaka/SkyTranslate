package ru.skytranslate.mc.ui;

/**
 * Палитра тёмной темы в стиле Skyblocker: графитовый фон, почти чёрные «колодцы»
 * под карточками, тонкие серые рамки, сиреневый акцент категорий и голубой акцент
 * активных элементов.
 */
public final class Theme {
	private Theme() {}

	public static final int BG_DIM = 0xB8000000;

	// Окно и панели
	public static final int PANEL = 0xFF202026;
	public static final int PANEL_2 = 0xFF17171D;
	public static final int TITLE_BAR = 0xFF202026;
	public static final int BORDER = 0xFF303036;
	public static final int ROW = 0xFF202026;
	public static final int ROW_BORDER = 0xFF303036;

	// Текст
	public static final int TEXT = 0xFFE8E8EE;
	public static final int TEXT_DIM = 0xFFC0C0C6;
	public static final int TEXT_MUTED = 0xFF8C8C98;
	public static final int TAB_INACTIVE = 0xFFAAAAAA;
	public static final int TITLE_TEXT = 0xFFE0E0E0;
	public static final int DESC_TEXT = 0xFFC0C0C0;

	// Акценты
	public static final int ACCENT = 0xFFA368EF;
	public static final int ACCENT_DARK = 0xFF6F48C9;
	public static final int CYAN = 0xFF55FFFF;
	public static final int CYAN_DARK = 0xFF2F9FB5;
	public static final int GREEN = 0xFF5AC54F;
	public static final int GREEN_DARK = 0xFF2E7D32;
	public static final int RED = 0xFFE05A5A;
	public static final int WARN = 0xFFFFC857;

	// Содержимое экрана настроек
	public static final int CARD = 0xFF202026;
	public static final int CARD_BORDER = 0xFF303036;
	public static final int CARD_DIVIDER = 0xFF404040;
	public static final int CARD_SHADOW = 0xFF07070C;
	public static final int WELL = 0xFF0B0B11;
	public static final int WELL_BORDER = 0xFF1C1C25;
	public static final int SIDEBAR = 0xFF17171D;
	public static final int SIDEBAR_BORDER = 0xFF2C2C36;
	public static final int SECTION_TEXT = 0xFFB58AF5;
	public static final int SECTION_LINE = 0xFF5B4A7A;
	public static final int ACTIVE_PROVIDER_BORDER = 0xFF3E7C86;
	public static final int ACTIVE_PROVIDER_TEXT = 0xFF9FEAF5;

	// Поля ввода
	public static final int FIELD_BG = 0xFF121218;
	public static final int FIELD_BORDER = 0xFF3C3C4A;
	public static final int FIELD_BORDER_FOCUS = 0xFF55C8DC;
	public static final int FIELD_BORDER_HOVER = 0xFF565668;

	// Кнопки
	public static final int BUTTON_BG = 0xFF2A2A33;
	public static final int BUTTON_BORDER = 0xFF4A4A58;

	// Всплывающие меню
	public static final int POPUP_BG = 0xFF191920;
	public static final int POPUP_BORDER = 0xFF4A4A5C;
	public static final int POPUP_HOVER = 0xFF2C2C3A;
}
