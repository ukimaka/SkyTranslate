package ru.skytranslate.mc;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.update.DataUpdater;
import ru.skytranslate.mc.ui.ConfirmDialog;
import ru.skytranslate.mc.ui.KeyNames;
import ru.skytranslate.mc.ui.StyledEditBox;
import ru.skytranslate.mc.ui.Theme;
import ru.skytranslate.mc.ui.UiDraw;

import java.awt.Desktop;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * Экран настроек SkyTranslate в визуальном стиле Skyblocker: тёмное окно с верхней плашкой,
 * левая панель «Категории» с центрированными вкладками, справа прокручиваемые карточки
 * с заголовком по центру, тонкими рамками, тумблерами-дорожками с рисками, слайдерами
 * с заполнением и квадратными бегунками.
 *
 * <p>Вся отрисовка карточек и контролов своя (без YACL/Dandelion/MoulConfig); EditBox
 * используется только для полей ввода. Тексты интерфейса — только на русском.</p>
 */
public final class ConfigScreen extends Screen {
	private static final String[] CATEGORIES = {
			"Основное", "Группы перевода", "Нейросеть", "Кэш", "Дополнительно", "О моде"
	};
	private static final String[] PROVIDER_IDS = {"gemini", "grok", "chatgpt", "deepseek", "openrouter", "local", "custom"};
	private static final String[] GROUP_IDS = {"items", "chat", "entities", "other"};

	// Типы карточек
	private static final int K_SECTION = 0;
	private static final int K_TOGGLE = 1;
	private static final int K_SLIDER = 2;
	private static final int K_BUTTON = 3;
	private static final int K_CHOICE = 4;
	private static final int K_KEY = 5;
	private static final int K_TEXT = 6;
	private static final int K_INFO = 7;
	private static final int K_GROUP = 8;
	private static final int K_PROVIDER = 9;
	private static final int K_ACCORDION = 10;

	// Метрики MoulConfig v4 (Skyblocker 6.12.0-beta.2): карточка минимум 55 (53 тело + 2 тень), шаг +5.
	private static final int CARD_BODY_MIN = 53;
	private static final int CARD_SHADOW = 2;
	private static final int CARD_GAP = 5;
	private static final int ACCORDION_H = 20;
	private static final int TAB_STEP = 15;

	private final SkyTranslateClient client;
	private final Config cfg;
	private int category;
	private int scroll;          // отображаемая прокрутка (анимированная), её же используют раскладка и клики
	private int scrollTarget;    // цель прокрутки (колесо, драг, трек)
	private long scrollLastNano = 0L;
	private final Map<String, ToggleAnim> toggleAnims = new HashMap<>();
	private static final long SCROLL_TAU_NANOS = 45_000_000L;   // ~150–200 мс до остановки
	private static final long TOGGLE_DURATION_NANOS = 160_000_000L;
	private int totalH;
	private String flash = "";
	private long flashUntil = 0L;

	private int panelX, panelY, panelW, panelH;
	private int guiScale = 2;
	private int pad = 10;
	// Внешние панели (как в Skyblocker/MoulConfig): слева категории 140 px, справа контент.
	private int sideOuterX, sideOuterY, sideOuterW, sideOuterH;
	private int conX, conY, conW, conH;
	// Внутренние тёмные вставки: список категорий и блок опций.
	private int sidebarX, sidebarY, sidebarW, sidebarH;
	private int wellX, wellY, wellW, wellH;
	private int cardX, cardW;
	private int magX, magY;

	private final List<Card> cards = new ArrayList<>();
	private final List<StyledEditBox> contentFields = new ArrayList<>();
	private final Set<String> expandedGroups = new HashSet<>(List.of(GROUP_IDS));
	private final Set<String> expandedAccordions = new HashSet<>();
	private final Map<String, String> providerFlash = new HashMap<>();
	private final Map<String, Long> providerFlashUntil = new HashMap<>();
	private boolean providersInitialized = false;
	private String expandedProvider = null;

	private StyledEditBox searchBox;
	private boolean searchOpen = false;
	private String searchQuery = "";
	private boolean suppressSearchRebuild = false;

	private Popup popup;
	private int keyCapture = -1; // -1 нет; 0 меню; 1 глубокий перевод; 2 оригинал
	private Card draggingSlider;
	private boolean draggingScrollbar = false;
	private int scrollbarDragOffset = 0;
	private boolean baseUpdating = false;

	// ---- Модели строк ----

	private static final class TreeChild {
		final String label;
		final String desc;
		final BooleanSupplier get;
		final Consumer<Boolean> set;
		final boolean confirmOnEnable;
		final String confirmTitle;
		final String confirmMessage;

		TreeChild(String label, String desc, BooleanSupplier get, Consumer<Boolean> set,
				boolean confirmOnEnable, String confirmTitle, String confirmMessage) {
			this.label = label;
			this.desc = desc == null ? "" : desc;
			this.get = get;
			this.set = set;
			this.confirmOnEnable = confirmOnEnable;
			this.confirmTitle = confirmTitle == null ? "Подтверждение" : confirmTitle;
			this.confirmMessage = confirmMessage == null ? "" : confirmMessage;
		}
	}

	private static final class Btn {
		final String label;
		final int style;
		final Runnable action;
		int x, y, w, h;

		Btn(String label, int style, Runnable action) {
			this.label = label;
			this.style = style;
			this.action = action;
		}
	}

	private static final class PopupItem {
		final String label;
		final boolean danger;
		final boolean selected;
		final Runnable action;

		PopupItem(String label, boolean danger, boolean selected, Runnable action) {
			this.label = label;
			this.danger = danger;
			this.selected = selected;
			this.action = action;
		}
	}

	private static final class Popup {
		final int x, y, w;
		final List<PopupItem> items;

		Popup(int x, int y, int w, List<PopupItem> items) {
			this.x = x;
			this.y = y;
			this.w = w;
			this.items = items;
		}
	}

	private static final class ChildLayout {
		int y, h;
		int toggleX, toggleY;
		int labelX, labelY;
		int descX, descY;
		List<String> descLines = List.of();
	}

	/** Состояние анимации одного тумблера: переживает перестройку карточек/поиск. */
	private static final class ToggleAnim {
		float current, target;
		long startNano, durationNano;

		ToggleAnim(boolean on) {
			current = target = on ? 1f : 0f;
			startNano = System.nanoTime();
			durationNano = 0L;
		}
	}

	private static final class Card {
		int kind;
		String title = "";
		String desc = "";
		String searchExtra = "";

		// тумблер
		BooleanSupplier getBool;
		Consumer<Boolean> setBool;
		boolean confirmOnEnable;
		String confirmTitle = "Подтверждение";
		String confirmMessage = "";

		// слайдер
		DoubleSupplier getNum;
		DoubleConsumer setNum;
		double min, max, step;
		DoubleFunction<String> fmt;

		// кнопка
		String buttonLabel = "";
		int buttonStyle = 0;
		Runnable action;
		int fixedW = 0;

		// выбор из списка
		String[] choiceLabels = new String[0];
		String[] choiceValues = new String[0];
		Supplier<String> getStr;
		Consumer<String> setStr;

		// клавиша
		int keyType = -1;

		// текстовое поле
		StyledEditBox box;

		// аккордеон-секция
		String accordionId = "";

		// группа-дерево
		String groupId = "";
		List<TreeChild> children = List.of();
		boolean expanded;
		final List<ChildLayout> childLayouts = new ArrayList<>();

		// провайдер
		String providerId = "";
		boolean providerExpanded;
		StyledEditBox provUrl, provModel, provKey;
		final List<Btn> buttons = new ArrayList<>();
		String statusText = "";
		int statusY = 0;

		// геометрия
		int x, y, w, h;
		int ctrlX, ctrlY, ctrlW, ctrlH;
		int descX, descY;
		List<String> descLines = List.of();
	}

	public ConfigScreen(SkyTranslateClient client) {
		this(client, 0);
	}

	public ConfigScreen(SkyTranslateClient client, int initialCategory) {
		super(Component.literal("SkyTranslate"));
		this.client = client;
		this.cfg = client.config();
		this.category = Math.max(0, Math.min(CATEGORIES.length - 1, initialCategory));
	}

	// ---- Жизненный цикл ----

	@Override
	protected void init() {
		computeLayout();
		contentFields.clear();
		popup = null;
		keyCapture = -1;
		draggingSlider = null;
		draggingScrollbar = false;

		searchBox = new StyledEditBox(font, 0, 0, 120, 18, Component.empty());
		searchBox.setMaxLength(80);
		searchBox.setHint(Component.literal("Поиск…"));
		searchBox.setValueFromStart(searchQuery);
		searchBox.setResponder(v -> {
			searchQuery = v == null ? "" : v;
			if (!suppressSearchRebuild && category >= 0) {
				positionSearchBox();
				resetScrollForSearch();
				rebuildContent();
			}
		});
		searchBox.visible = false;
		addRenderableWidget(searchBox);
		rebuildContent();
		positionSearchBox();
	}

	/** Не фокусировать поле ввода автоматически при открытии: фокус — только по клику. */
	@Override
	protected void setInitialFocus() { }

	@Override
	public void onClose() {
		save();
		super.onClose();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private void closeScreen() {
		save();
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) mc.setScreenAndShow(null);
	}

	// ---- Раскладка окна ----

	private void computeLayout() {
		// Точные метрики MoulConfigEditor: окно 500×400 (min(width-100/scale, 500)), pad = 20/max(2,scale).
		int scale = 2;
		Minecraft mc = Minecraft.getInstance();
		if (mc != null && mc.getWindow() != null) scale = Math.max(2, mc.getWindow().getGuiScale());
		guiScale = scale;
		pad = 20 / scale;
		int margin = Math.max(12, 100 / scale);
		panelW = Math.max(120, Math.min(500, width - margin));
		panelH = Math.max(120, Math.min(400, height - margin));
		panelX = (width - panelW) / 2;
		panelY = (height - panelH) / 2;

		// Внешние панели тела: слева 140 px (x+4..x+144), справа x+149..x+panelW-5, y+29..y+panelH-5.
		sideOuterX = panelX + 4;
		sideOuterY = panelY + 29;
		sideOuterW = 140;
		sideOuterH = panelH - 34;
		conX = panelX + 149;
		conY = sideOuterY;
		conW = panelW - 154;
		conH = sideOuterH;

		// Внутренние вставки: отступ pad, верх y+49+pad, низ panelH-5-pad.
		sidebarX = panelX + 4 + pad;
		sidebarY = panelY + 49 + pad;
		sidebarW = Math.max(60, 140 - 2 * pad);
		sidebarH = Math.max(40, panelH - 54 - 2 * pad);
		wellX = panelX + 149 + pad;
		wellY = panelY + 49 + pad;
		wellW = Math.max(80, panelW - 154 - 2 * pad);
		wellH = Math.max(40, panelH - 54 - 2 * pad);

		// Карточки: ширина innerW-20, x=innerLeft+5; полоса прокрутки справа 5/3 px.
		cardX = wellX + 5;
		cardW = Math.max(100, wellW - 20);

		// Лупа: (innerRight-20, innerTop-(20+pad)/2-9).
		magX = wellX + wellW - 20;
		magY = wellY - (20 + pad) / 2 - 9;
	}

	private int tabHeight() {
		return TAB_STEP;
	}

	private void positionSearchBox() {
		if (searchBox == null) return;
		boolean visible = searchOpen || (searchQuery != null && !searchQuery.isEmpty());
		searchBox.visible = visible;
		if (!visible) return;
		int right = wellX + wellW - 25;
		int textW = font.width(searchQuery == null ? "" : searchQuery);
		int w = Math.max(searchOpen ? 70 : 44, Math.min(200, textW + 22));
		w = Math.min(w, Math.max(44, right - (wellX + 8)));
		placeField(searchBox, right - w, magY, w, 18);
	}

	private void rebuildContent() {
		if (getFocused() != null && getFocused() != searchBox) setFocused(null);
		for (StyledEditBox b : contentFields) removeWidget(b);
		contentFields.clear();
		buildContent();
		filterContent();
		pruneContentFields();
		layoutContent();
	}

	private void buildContent() {
		cards.clear();
		if (searching()) {
			// Поиск по ВСЕМ категориям: каждая категория со своим заголовком, аккордеоны раскрыты.
			for (int cat = 0; cat < CATEGORIES.length; cat++) {
				section(CATEGORIES[cat]);
				buildCategory(cat);
			}
		} else {
			buildCategory(category);
		}
	}

	private void buildCategory(int cat) {
		switch (cat) {
			case 0 -> buildGeneral();
			case 1 -> buildGroups();
			case 2 -> buildNeural();
			case 3 -> buildCache();
			case 4 -> buildAdvanced();
			default -> buildAbout();
		}
	}

	private void filterContent() {
		String q = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
		if (q.isEmpty()) return;
		String[] words = q.split("\\s+");
		List<Card> keep = new ArrayList<>();
		for (int i = 0; i < cards.size(); i++) {
			Card c = cards.get(i);
			if (c.kind == K_SECTION) {
				boolean any = false;
				for (int j = i + 1; j < cards.size() && cards.get(j).kind != K_SECTION; j++) {
					Card n = cards.get(j);
					if (n.kind == K_GROUP ? groupMatches(n, words) : cardMatches(n, words)) { any = true; break; }
				}
				if (any) keep.add(c);
			} else if (c.kind == K_GROUP) {
				Card g = filterGroup(c, words);
				if (g != null) keep.add(g);
			} else if (cardMatches(c, words)) {
				keep.add(c);
			}
		}
		if (keep.isEmpty()) {
			Card c = new Card();
			c.kind = K_INFO;
			c.title = "Ничего не найдено";
			c.desc = "По запросу «" + searchQuery.trim() + "» ничего нет. Измените запрос.";
			keep.add(c);
		}
		cards.clear();
		cards.addAll(keep);
	}

	private static boolean containsAll(String text, String[] words) {
		String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
		for (String w : words) {
			if (w != null && !w.isEmpty() && !lower.contains(w)) return false;
		}
		return true;
	}

	private static String childText(TreeChild ch) {
		return (ch.label == null ? "" : ch.label) + " " + (ch.desc == null ? "" : ch.desc);
	}

	private static String groupText(Card c) {
		StringBuilder b = new StringBuilder();
		b.append(c.title == null ? "" : c.title).append(' ').append(c.desc == null ? "" : c.desc).append(' ')
				.append(c.searchExtra == null ? "" : c.searchExtra);
		for (TreeChild ch : c.children) b.append(' ').append(childText(ch));
		return b.toString();
	}

	private static boolean groupMatches(Card c, String[] words) {
		return containsAll(groupText(c), words);
	}

	private static Card filterGroup(Card c, String[] words) {
		String self = (c.title == null ? "" : c.title) + " " + (c.desc == null ? "" : c.desc) + " " + (c.searchExtra == null ? "" : c.searchExtra);
		boolean titleMatch = containsAll(self, words);
		List<TreeChild> keep = new ArrayList<>();
		for (TreeChild ch : c.children) {
			if (titleMatch || containsAll(childText(ch), words)) keep.add(ch);
		}
		if (keep.isEmpty()) return null;
		c.children = keep;
		c.expanded = true;
		return c;
	}

	private boolean cardMatches(Card c, String[] words) {
		StringBuilder b = new StringBuilder();
		b.append(c.title == null ? "" : c.title).append(' ').append(c.desc == null ? "" : c.desc).append(' ')
				.append(c.searchExtra == null ? "" : c.searchExtra).append(' ').append(c.buttonLabel == null ? "" : c.buttonLabel);
		if (c.kind == K_GROUP) {
			for (TreeChild ch : c.children) b.append(' ').append(childText(ch));
		}
		if (c.kind == K_CHOICE) {
			for (String l : c.choiceLabels) b.append(' ').append(l);
		}
		return containsAll(b.toString(), words);
	}

	private boolean fieldUsed(StyledEditBox b) {
		for (Card c : cards) {
			if (c.box == b || c.provUrl == b || c.provModel == b || c.provKey == b) return true;
		}
		return false;
	}

	private void pruneContentFields() {
		java.util.Iterator<StyledEditBox> it = contentFields.iterator();
		while (it.hasNext()) {
			StyledEditBox b = it.next();
			if (!fieldUsed(b)) {
				if (getFocused() == b) setFocused(null);
				removeWidget(b);
				it.remove();
			}
		}
	}

	// ---- Конструкторы карточек ----

	private static String nz(String s) {
		return s == null ? "" : s;
	}

	private static String safe(String s) {
		return s == null ? "" : s;
	}

	private Card section(String label) {
		Card c = new Card();
		c.kind = K_SECTION;
		c.title = label;
		cards.add(c);
		return c;
	}

	private boolean accOpen(String id) {
		return searching() || expandedAccordions.contains(id);
	}

	private void accordion(String id, String label) {
		if (searching()) return;
		Card c = new Card();
		c.kind = K_ACCORDION;
		c.accordionId = id;
		c.title = label;
		c.expanded = expandedAccordions.contains(id);
		cards.add(c);
	}

	private Card info(String title, String desc) {
		Card c = new Card();
		c.kind = K_INFO;
		c.title = title;
		c.desc = nz(desc);
		cards.add(c);
		return c;
	}

	private Card toggle(String title, String desc, BooleanSupplier get, Consumer<Boolean> set) {
		Card c = new Card();
		c.kind = K_TOGGLE;
		c.title = title;
		c.desc = nz(desc);
		c.getBool = get;
		c.setBool = set;
		c.searchExtra = "выключить";
		cards.add(c);
		return c;
	}

	private Card toggleConfirm(String title, String desc, BooleanSupplier get, Consumer<Boolean> set,
			String confirmTitle, String confirmMessage) {
		Card c = toggle(title, desc, get, set);
		c.confirmOnEnable = true;
		c.confirmTitle = confirmTitle;
		c.confirmMessage = confirmMessage;
		return c;
	}

	private Card slider(String title, String desc, double min, double max, double step,
			DoubleSupplier get, DoubleConsumer set, DoubleFunction<String> fmt) {
		Card c = new Card();
		c.kind = K_SLIDER;
		c.title = title;
		c.desc = nz(desc);
		c.min = min;
		c.max = max;
		c.step = step;
		c.getNum = get;
		c.setNum = set;
		c.fmt = fmt;
		cards.add(c);
		return c;
	}

	private Card button(String title, String desc, String label, int style, int width, Runnable action) {
		Card c = new Card();
		c.kind = K_BUTTON;
		c.title = title;
		c.desc = nz(desc);
		c.buttonLabel = label;
		c.buttonStyle = style;
		c.fixedW = width;
		c.action = action;
		cards.add(c);
		return c;
	}

	private Card choice(String title, String desc, int width, String[] labels, String[] values,
			Supplier<String> get, Consumer<String> set) {
		Card c = new Card();
		c.kind = K_CHOICE;
		c.title = title;
		c.desc = nz(desc);
		c.fixedW = width;
		c.choiceLabels = labels == null ? new String[0] : labels;
		c.choiceValues = values == null ? new String[0] : values;
		c.getStr = get;
		c.setStr = set;
		cards.add(c);
		return c;
	}

	private Card key(String title, String desc, int keyType) {
		Card c = new Card();
		c.kind = K_KEY;
		c.title = title;
		c.desc = nz(desc);
		c.keyType = keyType;
		c.searchExtra = "клавиша клавиши";
		cards.add(c);
		return c;
	}

	private Card text(String title, String desc, int width, int maxLen, String hint,
			Supplier<String> get, Consumer<String> set) {
		Card c = new Card();
		c.kind = K_TEXT;
		c.title = title;
		c.desc = nz(desc);
		c.fixedW = width;
		c.box = createField(maxLen, safe(get == null ? "" : get.get()), hint, 16, set);
		cards.add(c);
		return c;
	}

	private Card group(String id, String title, TreeChild... children) {
		Card c = new Card();
		c.kind = K_GROUP;
		c.groupId = id;
		c.title = title;
		c.children = new ArrayList<>(List.of(children));
		c.expanded = searching() || expandedGroups.contains(id);
		cards.add(c);
		return c;
	}

	private static TreeChild tc(String label, String desc, BooleanSupplier get, Consumer<Boolean> set) {
		return new TreeChild(label, desc, get, set, false, "", "");
	}

	private static TreeChild tcConfirm(String label, String desc, BooleanSupplier get, Consumer<Boolean> set,
			String confirmTitle, String confirmMessage) {
		return new TreeChild(label, desc, get, set, true, confirmTitle, confirmMessage);
	}

	private StyledEditBox createField(int maxLen, String value, String hint, int height, Consumer<String> onText) {
		StyledEditBox box = new StyledEditBox(font, 0, 0, 100, height, Component.empty());
		placeField(box, 0, 0, 100, height);
		box.setMaxLength(Math.max(8, maxLen));
		// Длинные значения (адрес API, модель, репозиторий) показываем с начала, а не с конца.
		box.setValueFromStart(value);
		box.setHint(Component.literal(hint == null ? "" : hint));
		box.setResponder(v -> {
			if (onText != null) onText.accept(v == null ? "" : v);
			save();
		});
		box.visible = false;
		contentFields.add(box);
		addRenderableWidget(box);
		return box;
	}

	private static void placeField(StyledEditBox b, int x, int y, int w, int h) {
		// Стиль MoulConfig: текст с отступом 4 px, рамка 1 px по внешнему прямоугольнику.
		int iw = Math.max(20, w - 8);
		b.setX(x + 4);
		b.setY(y);
		b.setWidth(iw);
		b.setHeight(h);
		b.setOuterRect(x, y, w, h);
	}

	// ---- Вкладка «Основное» ----

	private void buildGeneral() {
		toggle("Включить мод", "", () -> cfg.enabled, v -> cfg.enabled = v);
		toggle("Показывать непроверенные переводы", "", () -> cfg.showReview, v -> cfg.showReview = v);
		accordion("keys", "Клавиши");
		if (accOpen("keys")) {
			key("Меню настроек", "", 0);
			key("Глубокий перевод", deepKeyDescription(), 1);
			key("Alt — показать оригинал", "", 2);
		}
		accordion("reset", "Сброс");
		if (accOpen("reset")) {
			button("Сбросить настройки", "", "Сбросить", 3, 0, () -> confirm("Сброс настроек", "Сбросить настройки мода к значениям по умолчанию? Ключи API, кэш, база, глоссарий и ручные правки сохранятся.", () -> {
				client.resetConfigToDefaults();
				setFlash("Настройки сброшены к значениям по умолчанию.");
			}, null));
		}
	}

	private String deepKeyDescription() {
		int code = client.deepKeyCode();
		if (code <= 0) return "Клавиша не назначена. Назначьте её, чтобы запускать глубокий перевод.";
		String key = KeyNames.keyName(code);
		return "Наведите курсор и нажмите " + key + "; в чате — Alt+" + key + ".";
	}

	// ---- Вкладка «Группы перевода» ----

	private void buildGroups() {
		group("items", "Предметы",
				tc("Название", "", () -> cfg.groups.itemNames, v -> cfg.groups.itemNames = v),
				tc("Характеристики", "", () -> cfg.groups.itemStats, v -> cfg.groups.itemStats = v),
				tc("Описание", "", () -> cfg.groups.itemLore, v -> cfg.groups.itemLore = v),
				tc("Способности", "", () -> cfg.groups.abilities, v -> cfg.groups.abilities = v));
		group("chat", "Чат",
				tc("Сообщения NPC", "", () -> cfg.groups.npcDialogue, v -> cfg.groups.npcDialogue = v),
				tcConfirm("Сообщения игроков", "Текст игроков отправляется провайдеру нейросети.", () -> cfg.groups.playerMessages, v -> cfg.groups.playerMessages = v,
						"Сообщения игроков", "Перевод сообщений игроков отправляет их текст провайдеру нейросети. Продолжить?"),
				tc("Системные сообщения", "", () -> cfg.groups.systemMessages, v -> cfg.groups.systemMessages = v));
		group("entities", "Сущности",
				tc("Имена мобов", "", () -> cfg.groups.mobs, v -> cfg.groups.mobs = v),
				tc("Имена NPC", "", () -> cfg.groups.npcs, v -> cfg.groups.npcs = v));
		group("other", "Другое",
				tc("Переводить меню других модов", "В том числе компактный список SkyblockAddons.", () -> cfg.groups.otherModsMenus, v -> cfg.groups.otherModsMenus = v),
				tc("Custom Scoreboard", "Переводить строки scoreboard этого мода.", () -> cfg.groups.customScoreboard, v -> cfg.groups.customScoreboard = v),
				tc("Названия контейнеров меню", "", () -> cfg.groups.containerTitles, v -> cfg.groups.containerTitles = v),
				tc("Босс-бар", "", () -> cfg.groups.bossBar, v -> cfg.groups.bossBar = v),
				tc("Таблички", "Текст игрока не переводится.", () -> cfg.groups.signs, v -> cfg.groups.signs = v),
				tc("Названия локаций", "Если выключено, не переводятся даже в scoreboard.", () -> cfg.groups.locations, v -> cfg.groups.locations = v));
	}

	// ---- Вкладка «Нейросеть» ----

	private void buildNeural() {
		ensureProviders();
		if (!providersInitialized) {
			providersInitialized = true;
			expandedProvider = null;
		}
		if (expandedProvider != null && !providerExists(expandedProvider)) expandedProvider = null;

		toggleConfirm("Включить Нейросетевой перевод",
				"При выключении новые запросы не отправляются; база и кэш остаются.",
				() -> cfg.llmEnabled, v -> cfg.llmEnabled = v,
				"Включить нейросетевой перевод?", "Автоматический перевод нейросетью может быть плохого качества. Продолжить?");

		accordion("providers", "Провайдеры");
		if (accOpen("providers")) {
			for (String id : PROVIDER_IDS) buildProviderCard(id);
			info("Локальная нейросеть", "Ollama, LM Studio или llama.cpp: http://127.0.0.1:11434/v1, модель qwen3.5:9b; ключ не нужен. Для Ollama: ollama pull qwen3.5:9b, затем ollama serve.");
		}

		accordion("deep", "Глубокая настройка");
		if (accOpen("deep")) {
			slider("Температура", "Меньше — стабильнее, больше — разнообразнее.", 0, 1, 0.05,
					() -> cfg.provider.temperature, v -> cfg.provider.temperature = v,
					v -> String.format(Locale.ROOT, "%.2f", v).replace('.', ','));
			slider("Токенов на ответ", "", 256, 4096, 64,
					() -> cfg.provider.maxTokens, v -> cfg.provider.maxTokens = (int) Math.round(v),
					v -> String.valueOf((int) Math.round(v)));
			slider("Запросов в день", "0 — без ограничений.", 0, 2000, 50,
					() -> cfg.provider.dailyRequests, v -> cfg.provider.dailyRequests = (int) Math.round(v),
					v -> String.valueOf((int) Math.round(v)));
			slider("Токенов в день", "0 — без ограничений.", 0, 4_000_000, 100_000,
					() -> cfg.provider.dailyTokens, v -> cfg.provider.dailyTokens = (int) Math.round(v),
					v -> String.valueOf((int) Math.round(v)));
			slider("Размер очереди", "", 8, 256, 8,
					() -> cfg.limits.maxQueue, v -> cfg.limits.maxQueue = (int) Math.round(v),
					v -> String.valueOf((int) Math.round(v)));
			slider("Строк в запросе", "", 1, 60, 1,
					() -> cfg.limits.maxBatchItems, v -> cfg.limits.maxBatchItems = (int) Math.round(v),
					v -> String.valueOf((int) Math.round(v)));
			slider("Символов в запросе", "", 500, 12000, 250,
					() -> cfg.limits.maxBatchChars, v -> cfg.limits.maxBatchChars = (int) Math.round(v),
					v -> String.valueOf((int) Math.round(v)));
			info("Стиль и agents.md", "Файл: agents.md в папке настроек. Текст дополняет указания нейросети.");
		}

		accordion("wiki", "Вики-контекст");
		if (accOpen("wiki")) {
			toggle("Использовать вики", "Брать выдержки из hypixelskyblock.minecraft.wiki для глубокого перевода (H).", () -> cfg.wiki.enabled, v -> cfg.wiki.enabled = v);
			choice("Режим вики", "Авто — когда нужен контекст; по запросу — только для H; всегда — везде.", 80,
					new String[]{"Авто", "По запросу", "Всегда", "Выкл."},
					new String[]{"AUTO", "ON_DEMAND", "ALWAYS", "OFF"},
					() -> cfg.wiki.mode, v -> cfg.wiki.mode = v);
			slider("Статей вики", "", 1, 4, 1,
					() -> cfg.wiki.maxPages, v -> cfg.wiki.maxPages = (int) Math.round(v),
					v -> String.valueOf((int) Math.round(v)));
		}
	}

	private Config.Providers ensureProviders() {
		if (cfg.providers == null) cfg.providers = new Config.Providers();
		try {
			cfg.activePreset();
		} catch (Throwable ignored) {
			cfg.providers.ensureDefaults();
		}
		return cfg.providers;
	}

	private static boolean providerExists(String id) {
		if (id == null) return false;
		for (String p : PROVIDER_IDS) if (p.equals(id)) return true;
		return false;
	}

	private static String providerTitle(String id) {
		return switch (id == null ? "" : id) {
			case "gemini" -> "Gemini (рекомендуется)";
			case "grok" -> "Grok";
			case "chatgpt" -> "ChatGPT";
			case "deepseek" -> "DeepSeek";
			case "openrouter" -> "OpenRouter";
			case "local" -> "Локальная нейросеть (Ollama)";
			case "custom" -> "Совместимый с OpenAI";
			default -> id == null ? "Провайдер" : id;
		};
	}

	private static String providerShortTitle(String id) {
		return switch (id == null ? "" : id) {
			case "gemini" -> "Gemini";
			case "grok" -> "Grok";
			case "chatgpt" -> "ChatGPT";
			case "deepseek" -> "DeepSeek";
			case "openrouter" -> "OpenRouter";
			case "local" -> "Локальная";
			case "custom" -> "Совместимый с OpenAI";
			default -> id == null ? "провайдер" : id;
		};
	}

	private String activeProviderId() {
		try {
			if (cfg.providers == null) return "gemini";
			String a = cfg.providers.active;
			return a == null || a.isBlank() ? "gemini" : a;
		} catch (Throwable t) {
			return "gemini";
		}
	}

	private void buildProviderCard(String id) {
		Config.ProviderPreset p = cfg.preset(id);
		if (p == null) return;
		Card c = new Card();
		c.kind = K_PROVIDER;
		c.providerId = id;
		c.title = providerTitle(id);
		c.searchExtra = "провайдер адрес api модель ключ проверить подключение очистить использовать выбран статус "
				+ safe(p.baseUrl) + " " + safe(p.model);
		c.providerExpanded = id.equals(expandedProvider);
		if (c.providerExpanded) {
			// Поле ключа пустое и без подсказки: сохранённый ключ не показываем и не подсказываем «введите новый».
			c.provUrl = createField(300, safe(p.baseUrl), "https://…", 16, v -> {
				Config.ProviderPreset q = cfg.preset(id);
				if (q != null) q.baseUrl = v == null ? "" : v.trim();
			});
			c.provModel = createField(120, safe(p.model), "Название модели", 16, v -> {
				Config.ProviderPreset q = cfg.preset(id);
				if (q != null) q.model = v == null ? "" : v.trim();
			});
			if (!"local".equals(id)) {
				c.provKey = createField(256, "", "", 16, v -> {
					Config.ProviderPreset q = cfg.preset(id);
					if (q != null && v != null && !v.isBlank()) q.apiKey = v.trim();
				});
			}
		}
		c.statusText = providerStatusDisplay(id);
		cards.add(c);
	}

	private String providerStatusDisplay(String id) {
		long now = System.currentTimeMillis();
		Long until = providerFlashUntil.get(id);
		if (until != null && now < until) {
			String f = providerFlash.get(id);
			if (f != null && !f.isBlank()) return f;
		}
		try {
			String s = client.providerStatus(id);
			return s == null || s.isBlank() ? ("local".equals(id) ? "Сервер не проверен" : "Ключ не задан") : s;
		} catch (Throwable t) {
			return "local".equals(id) ? "Сервер не проверен" : "Ключ не задан";
		}
	}

	private static int statusColor(String s) {
		String l = s == null ? "" : s.toLowerCase(Locale.ROOT);
		if (l.contains("проверяю")) return 0xFFBFE9F2;
		if (l.contains("не задан") || l.contains("нет ключа") || l.contains("не указан")) return 0xFFE6B566;
		if (l.contains("ошибк") || l.contains("нет связи") || l.contains("не удалось") || l.contains("недоступ") || l.contains("неверн")
				|| l.contains("fail") || l.contains("exception") || l.contains("таймаут") || l.contains("превыш") || l.contains("отклон")) return 0xFFE88A8A;
		if (l.contains("лимит") || l.contains("выключена")) return 0xFFE6B566;
		if (l.contains("готова") || l.contains("сохранён") || l.contains("работает") || l.contains("успешн") || l.contains("подключен") || l.contains("доступн")) return 0xFF8FD98A;
		return 0xFFC0C0C0;
	}

	private void updateProviderStatusCard(String id, String text) {
		for (Card c : cards) {
			if (c.kind == K_PROVIDER && id != null && id.equals(c.providerId)) c.statusText = text == null ? "" : text;
		}
	}

	private void startProviderCheck(String id) {
		if (id == null) return;
		providerFlash.put(id, "Проверяю подключение…");
		providerFlashUntil.put(id, System.currentTimeMillis() + 180_000L);
		updateProviderStatusCard(id, "Проверяю подключение…");
		setFlash("Проверяю подключение…");
		client.checkProvider(id, msg -> {
			String out = msg == null || msg.isBlank() ? "Нет ответа от провайдера" : msg;
			providerFlash.put(id, out);
			providerFlashUntil.put(id, System.currentTimeMillis() + 15_000L);
			Minecraft mc = Minecraft.getInstance();
			Runnable apply = () -> {
				if (mc != null && mc.gui.screen() == this) {
					updateProviderStatusCard(id, out);
					setFlash(out);
				}
			};
			if (mc != null) mc.execute(apply);
			else apply.run();
		});
	}

	private void setActiveProvider(String id) {
		if (id == null || id.equals(activeProviderId())) return;
		ensureProviders();
		cfg.providers.active = id;
		expandedProvider = id;
		save();
		setFlash("Активный провайдер: " + providerShortTitle(id));
		rebuildContent();
	}

	// ---- Вкладка «Кэш» ----

	private void buildCache() {
		button("Очистить автоматические переводы", "Только автоматические переводы; ручные правки и глоссарий остаются.", "Очистить", 3, 0,
				() -> confirm("Очистить автоматические переводы", "Удалить все автоматические переводы нейросети из кэша? Ручные правки, база и глоссарий сохранятся.", () -> {
					try {
						client.store().clearAuto();
						setFlash("Автоматические переводы очищены.");
					} catch (Throwable e) {
						setFlash("Не удалось очистить кэш: " + e.getMessage());
					}
				}, null)).searchExtra = "кэш удалить очистка";
		button("Экспорт кэша", "Сохраняет кэш в JSON в папку exports.", "Экспорт", 0, 0, () -> {
			try {
				Path dir = client.cacheDir().resolve("exports");
				Files.createDirectories(dir);
				String name = "cache-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".json";
				Path file = dir.resolve(name);
				int n = client.store().exportCacheJson(file);
				setFlash("Экспортировано записей: " + n + " • " + file.getFileName());
			} catch (Exception e) {
				setFlash("Не удалось экспортировать кэш: " + e.getMessage());
			}
		});
		button("Импорт кэша", "Загружает последний экспорт из папки exports.", "Импорт", 0, 0, () -> {
			String msg;
			try {
				Path dir = client.cacheDir().resolve("exports");
				if (!Files.isDirectory(dir)) {
					msg = "Нет каталога exports — сначала сделайте экспорт.";
				} else {
					Path latest = null;
					try (var stream = Files.list(dir)) {
						latest = stream.filter(p -> p.getFileName().toString().startsWith("cache-") && p.getFileName().toString().endsWith(".json"))
								.max(java.util.Comparator.comparing(p -> p.getFileName().toString())).orElse(null);
					}
					if (latest == null) {
						msg = "В каталоге exports нет файлов cache-*.json.";
					} else {
						var res = client.store().importCacheJson(latest);
						if (!res.error().isBlank()) msg = "Импорт не выполнен: " + res.error();
						else msg = "Импорт " + latest.getFileName() + ": ручных " + res.users() + ", автоматических " + res.autos() + ", пропущено " + res.skipped();
					}
				}
			} catch (Exception e) {
				msg = "Не удалось импортировать кэш: " + e.getMessage();
			}
			setFlash(msg);
		});
		button("Редактор кэша", "Просмотр и правка сохранённых переводов.", "Открыть", 0, 0, () -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) mc.setScreenAndShow(new CacheEditorScreen(client));
		});
		button("Редактор Глоссария", "Термины и правила перевода.", "Открыть", 0, 0, () -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) mc.setScreenAndShow(new GlossaryEditorScreen(client));
		});
		button("Обновить базу переводов", "Скачать свежую базу с GitHub; правки и кэш сохраняются.", "Обновить", 0, 0, this::updateBaseNow);
	}

	private void updateBaseNow() {
		if (baseUpdating) return;
		baseUpdating = true;
		setFlash("Скачиваю свежую базу переводов…");
		Thread t = new Thread(() -> {
			DataUpdater.Outcome o;
			try {
				o = client.checkUpdatesNow(true);
			} catch (Throwable e) {
				o = null;
			}
			final DataUpdater.Outcome out = o;
			Minecraft mc = Minecraft.getInstance();
			Runnable done = () -> {
				baseUpdating = false;
				String msg;
				if (out == null) msg = "Не удалось обновить базу переводов.";
				else if (out.message() == null || out.message().isBlank()) msg = "Проверка обновлений завершена.";
				else msg = out.message();
				setFlash(msg);
			};
			if (mc != null) mc.execute(done);
			else done.run();
		}, "SkyTranslate-manual-update");
		t.setDaemon(true);
		t.start();
	}

	// ---- Вкладка «Дополнительно» ----

	private void buildAdvanced() {
		accordion("update", "Обновление базы переводов");
		if (accOpen("update")) {
			toggle("Автообновление базы переводов", "", () -> cfg.update.autoUpdate, v -> cfg.update.autoUpdate = v);
			slider("Интервал проверки", "", 1, 72, 1,
					() -> cfg.update.intervalHours, v -> cfg.update.intervalHours = (int) Math.round(v),
					v -> ((int) Math.round(v)) + " ч");
			text("Репозиторий базы", "", 220, 100, "ukimaka/SkyTranslate-data",
					() -> cfg.update.repo, v -> cfg.update.repo = v == null ? "" : v.trim());
		}

		accordion("security", "Безопасность и отладка");
		if (accOpen("security")) {
			toggle("Безопасный режим", "Запросы только к нейросети на этом компьютере (localhost).", () -> cfg.safeMode, v -> cfg.safeMode = v);
			toggle("Отладка", "", () -> cfg.debug, v -> cfg.debug = v);
			button("Диагностический дамп", "JSON с версиями и настройками без ключей; может содержать текст.", "Сделать", 0, 0, () -> {
				try {
					Path file = DebugDump.write(client);
					setFlash("Диагностический дамп: " + file.getFileName());
				} catch (Exception e) {
					setFlash("Не удалось создать дамп: " + e.getMessage());
				}
			});
		}

		accordion("files", "Файлы");
		if (accOpen("files")) {
			info("Конфиг", "Файл настроек: " + client.configManager().file());
			info("Кэш и экспорт", "Каталог: " + client.cacheDir());
		}
	}

	// ---- Вкладка «О моде» ----

	private void buildAbout() {
		info("Версия", SkyTranslateMod.VERSION + " • Minecraft 26.3 • Fabric");
		info("Назначение", "Русская локализация Hypixel SkyBlock. Текст переводится только при отрисовке; данные игры не изменяются.");
		info("Лицензия", "Код и база переводов — MIT; часть данных — NEU-REPO (MIT). Hypixel SkyBlock — товарный знак Hypixel Inc.; проект не связан с Hypixel.");

		accordion("links", "Ссылки");
		if (accOpen("links")) {
			button("GitHub (код)", "", "Открыть", 0, 0, () -> openUrl("https://github.com/ukimaka/SkyTranslate"));
			button("GitHub (база)", "", "Открыть", 0, 0, () -> openUrl("https://github.com/ukimaka/SkyTranslate-data"));
		}

		accordion("thanks", "Благодарности");
		if (accOpen("thanks")) {
			button("Hypixel SkyBlock Wiki", "", "Открыть", 0, 0, () -> openUrl("https://hypixelskyblock.minecraft.wiki/"));
			info("NEU-REPO", "Английские названия и описания предметов (MIT).");
			info("Сообщество", "Skyblocker и SkyHanni — ориентир по интерфейсу и совместимости.");
			info("Дисклеймер", "Без внутриигровых покупок и сбора персональных данных; наружу отправляется только текст для перевода выбранному провайдеру нейросети.");
		}
	}

	private void openUrl(String url) {
		try {
			if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
				Desktop.getDesktop().browse(URI.create(url));
				setFlash("Открыто в браузере: " + url);
			} else {
				setFlash(url);
			}
		} catch (Exception e) {
			setFlash(url);
		}
	}

	// ---- Общие действия ----

	private void save() {
		if (client != null && client.configManager() != null) client.configManager().save();
	}

	private void setFlash(String message) {
		String m = message == null ? "" : message.replace('\n', ' ').replace('\r', ' ').trim();
		this.flash = m;
		this.flashUntil = m.isEmpty() ? 0L : System.currentTimeMillis() + 12_000L;
	}

	/** Показать сообщение в футере (в т.ч. на только что открытом экране). */
	public void flashMessage(String message) {
		setFlash(message);
	}

	private static int flashColor(String s) {
		String l = s == null ? "" : s.toLowerCase(Locale.ROOT);
		if (l.contains("не удалось") || l.contains("ошибк") || l.contains("нет связи") || l.contains("не выполнен") || l.contains("нет каталога") || l.contains("не задан")) return 0xFFE88A8A;
		if (l.contains("обновлен") || l.contains("готов") || l.contains("сохран") || l.contains("назначен") || l.contains("сброшен") || l.contains("очищен") || l.contains("включён") || l.contains("выключен") || l.contains("экспортир") || l.contains("импорт") || l.contains("активн") || l.contains("открыт") || l.contains("дамп") || l.contains("скачан") || l.contains("установлен") || l.contains("работает") || l.contains("успешн") || l.contains("доступн")) return 0xFF9FE0A0;
		return 0xFFEAD48C;
	}

	private void confirm(String title, String message, Runnable onYes, Runnable onNo) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) return;
		popup = null;
		keyCapture = -1;
		draggingSlider = null;
		draggingScrollbar = false;
		mc.setScreenAndShow(new ConfirmDialog(client, title, message, "Да", "Нет",
				() -> {
					if (onYes != null) onYes.run();
					save();
					reopen();
				},
				() -> {
					if (onNo != null) onNo.run();
					save();
					reopen();
				}));
	}

	private void reopen() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) return;
		ConfigScreen ns = new ConfigScreen(client, category);
		ns.scroll = scroll;
		ns.scrollTarget = scrollTarget;
		ns.toggleAnims.putAll(toggleAnims);
		ns.searchOpen = searchOpen;
		ns.searchQuery = searchQuery;
		ns.expandedProvider = expandedProvider;
		ns.providersInitialized = providersInitialized;
		ns.expandedGroups.clear();
		ns.expandedGroups.addAll(expandedGroups);
		ns.expandedAccordions.clear();
		ns.expandedAccordions.addAll(expandedAccordions);
		ns.providerFlash.putAll(providerFlash);
		ns.providerFlashUntil.putAll(providerFlashUntil);
		ns.flash = flash;
		ns.flashUntil = flashUntil;
		ns.baseUpdating = baseUpdating;
		mc.setScreenAndShow(ns);
	}

	private void selectCategory(int idx) {
		if (idx < 0 || idx >= CATEGORIES.length) return;
		boolean wasSearch = searchOpen || (searchQuery != null && !searchQuery.isEmpty());
		if (idx == category && !wasSearch) return;
		category = idx;
		scroll = 0;
		scrollTarget = 0;
		scrollLastNano = 0L;
		popup = null;
		keyCapture = -1;
		draggingSlider = null;
		draggingScrollbar = false;
		if (wasSearch) clearSearchState(false);
		rebuildContent();
		positionSearchBox();
	}

	// ---- Поиск (глобальный, как в MoulConfig: по всем категориям) ----

	private boolean searching() {
		return searchQuery != null && !searchQuery.trim().isEmpty();
	}

	/** Фокус на поиск: клик по лупе / Ctrl+F. Поле показывается inline слева от лупы. */
	private void focusSearch() {
		searchOpen = true;
		positionSearchBox();
		if (searchBox != null) {
			setFocused(searchBox);
			if (searchQuery != null && !searchQuery.isEmpty()) {
				searchBox.moveCursorToEnd(false);
				searchBox.setHighlightPos(searchBox.getValue().length());
			} else {
				searchBox.moveCursorToStart(false);
				searchBox.setHighlightPos(0);
			}
		}
	}

	private void clearSearchState(boolean keepOpen) {
		searchQuery = "";
		if (searchBox != null) {
			suppressSearchRebuild = true;
			searchBox.setValue("");
			suppressSearchRebuild = false;
		}
		searchOpen = keepOpen;
		if (!keepOpen && getFocused() == searchBox) setFocused(null);
	}

	/** ПКМ по лупе: очистить и закрыть поиск, вернуться к текущей вкладке. */
	private void clearSearchAndClose() {
		clearSearchState(false);
		resetScrollForSearch();
		rebuildContent();
		positionSearchBox();
	}

	/** Сброс прокрутки в начало при изменении поискового запроса/результатов. */
	private void resetScrollForSearch() {
		scroll = 0;
		scrollTarget = 0;
		scrollLastNano = 0L;
	}

	/** ПКМ по полю: очистить, оставить фокус для нового запроса. */
	private void clearSearchKeepFocus() {
		clearSearchState(true);
		resetScrollForSearch();
		rebuildContent();
		positionSearchBox();
		if (searchBox != null) {
			setFocused(searchBox);
			searchBox.moveCursorToStart(false);
			searchBox.setHighlightPos(0);
		}
	}

	// ---- Клавиши ----

	private int keyCodeFor(int type) {
		return switch (type) {
			case 0 -> client.menuKeyCode();
			case 1 -> client.deepKeyCode();
			default -> client.originalKeyCode();
		};
	}

	private String keyDisplay(int type, int code) {
		return type == 2 ? KeyNames.originalKeyName(code) : KeyNames.menuKeyName(code);
	}

	private boolean keyUnset(int type, int code) {
		return type == 2 ? KeyNames.originalKeyUnset(code) : KeyNames.menuKeyUnset(code);
	}

	private void assignKey(int type, int code) {
		switch (type) {
			case 0 -> client.setMenuKeyCode(code);
			case 1 -> client.setDeepKeyCode(code);
			default -> client.setOriginalKeyCode(code);
		}
		save();
		rebuildContent();
		setFlash("Клавиша назначена: " + KeyNames.keyName(code));
	}

	private void clearKey(int type) {
		switch (type) {
			case 0 -> client.setMenuKeyCode(-1);
			case 1 -> client.setDeepKeyCode(-1);
			default -> client.setOriginalKeyCode(-2);
		}
		save();
		rebuildContent();
		setFlash("Клавиша убрана.");
	}

	private void resetKey(int type) {
		switch (type) {
			case 0 -> client.resetMenuKey();
			case 1 -> client.resetDeepKey();
			default -> client.resetOriginalKey();
		}
		save();
		rebuildContent();
		setFlash("Клавиша сброшена к значению по умолчанию.");
	}

	// ---- Всплывающие меню ----

	private void openPopup(List<PopupItem> items, int anchorX, int anchorY, int minW) {
		int w = Math.max(96, minW);
		for (PopupItem it : items) w = Math.max(w, font.width(it.label) + 34);
		int h = items.size() * 18 + 6;
		int x = anchorX;
		int y = anchorY;
		if (x + w > panelX + panelW - 8) x = panelX + panelW - 8 - w;
		if (x < panelX + 8) x = panelX + 8;
		if (y + h > panelY + panelH - 8) y = panelY + panelH - 8 - h;
		if (y < panelY + 8) y = panelY + 8;
		popup = new Popup(x, y, w, items);
	}

	private int popupIndexAt(double mx, double my) {
		if (popup == null) return -1;
		if (mx < popup.x || mx >= popup.x + popup.w) return -1;
		int top = popup.y + 3;
		for (int i = 0; i < popup.items.size(); i++) {
			int iy = top + i * 18;
			if (my >= iy && my < iy + 18) return i;
		}
		return -1;
	}

	private void openKeyMenu(Card c) {
		List<PopupItem> items = new ArrayList<>();
		items.add(new PopupItem("Изменить", false, false, () -> {
			keyCapture = c.keyType;
			rebuildContent();
		}));
		items.add(new PopupItem("Сбросить", false, false, () -> resetKey(c.keyType)));
		// «Убрать» — всегда последним пунктом, красным.
		items.add(new PopupItem("Убрать", true, false, () -> clearKey(c.keyType)));
		openPopup(items, c.ctrlX, c.ctrlY + 18, Math.max(112, c.ctrlW));
	}

	private void openChoiceMenu(Card c) {
		String cur = c.getStr == null ? "" : c.getStr.get();
		List<PopupItem> items = new ArrayList<>();
		for (int i = 0; i < c.choiceValues.length; i++) {
			final String val = c.choiceValues[i];
			final String lab = i < c.choiceLabels.length ? c.choiceLabels[i] : val;
			boolean sel = val.equalsIgnoreCase(cur == null ? "" : cur);
			items.add(new PopupItem(lab, false, sel, () -> {
				if (c.setStr != null) c.setStr.accept(val);
				save();
			}));
		}
		openPopup(items, c.ctrlX, c.ctrlY + 16, Math.max(96, 80));
	}

	// ---- Перенос текста ----

	private List<String> wrapText(String text, int maxW) {
		List<String> out = new ArrayList<>();
		if (text == null || text.isEmpty()) return out;
		int w = Math.max(24, maxW);
		for (String para : text.split("\n", -1)) {
			if (para.isEmpty()) {
				out.add("");
				continue;
			}
			String[] words = para.split(" ", -1);
			StringBuilder line = new StringBuilder();
			for (String word : words) {
				String cand = line.length() == 0 ? word : line + " " + word;
				if (font.width(cand) <= w) {
					line.setLength(0);
					line.append(cand);
					continue;
				}
				if (line.length() > 0) {
					out.add(line.toString());
					line.setLength(0);
				}
				String rest = word;
				while (rest.length() > 1 && font.width(rest) > w) {
					int n = rest.length() - 1;
					while (n > 1 && font.width(rest.substring(0, n)) > w) n--;
					out.add(rest.substring(0, n));
					rest = rest.substring(n);
				}
				line.append(rest);
			}
			out.add(line.toString());
		}
		return out;
	}

	// ---- Раскладка содержимого ----

	private void layoutContent() {
		totalH = 0;
		if (!cards.isEmpty()) {
			int base = wellY + 5;
			for (int pass = 0; pass < 3; pass++) {
				int y = base - scroll;
				int sum = 0;
				// Карточки внутри раскрытого аккордеона идут с отступом слева 20 px и справа 14 px (как у эталона).
				boolean nested = false;
				for (Card c : cards) {
					int step;
					if (c.kind == K_ACCORDION) {
						c.x = cardX;
						c.w = cardW;
						nested = c.expanded;
						c.y = y;
						c.h = ACCORDION_H;
						step = c.h + CARD_SHADOW + 3;
					} else if (c.kind == K_SECTION) {
						nested = false;
						c.x = cardX;
						c.w = cardW;
						c.y = y;
						c.h = ACCORDION_H;
						step = c.h + CARD_SHADOW + 3;
					} else {
						if (nested) {
							c.x = cardX + 20;
							c.w = Math.max(120, cardW - 34);
						} else {
							c.x = cardX;
							c.w = cardW;
						}
						if (c.kind == K_GROUP) {
							layoutGroup(c, y);
							step = c.h + (c.expanded ? CARD_SHADOW + CARD_GAP : CARD_SHADOW + 3);
						} else if (c.kind == K_PROVIDER) {
							layoutProvider(c, y);
							step = c.h + (c.providerExpanded ? CARD_SHADOW + CARD_GAP : CARD_SHADOW + 3);
						} else {
							layoutSimple(c, y);
							step = c.h + CARD_SHADOW + CARD_GAP;
						}
					}
					y += step;
					sum += step;
				}
				totalH = sum + 10;
				int max = Math.max(0, totalH - wellH);
				boolean changed = false;
				if (scroll > max) { scroll = max; changed = true; }
				if (scroll < 0) { scroll = 0; changed = true; }
				if (scrollTarget > max) scrollTarget = max;
				if (scrollTarget < 0) scrollTarget = 0;
				if (!changed) break;
			}
		} else {
			scroll = 0;
			scrollTarget = 0;
		}
		int clipX0 = wellX + 1, clipY0 = wellY + 1, clipX1 = wellX + wellW - 1, clipY1 = wellY + wellH - 1;
		for (StyledEditBox b : contentFields) {
			boolean vis = b.outerX() >= clipX0 && b.outerX() + b.outerW() <= clipX1
					&& b.outerY() >= clipY0 && b.outerY() + b.outerH() <= clipY1;
			b.visible = vis;
			if (!vis && getFocused() == b) setFocused(null);
		}
	}

	private void layoutSimple(Card c, int y) {
		c.y = y;
		int w = c.w;
		// Карточки без контрола (K_INFO): текст на всю ширину карточки (x+10..w-20), без пустой левой трети.
		if (c.kind == K_INFO) {
			c.descX = c.x + 10;
			c.descLines = wrapText(c.desc, Math.max(40, w - 20));
			c.descY = y + 22;
			c.ctrlW = 0;
			c.ctrlH = 0;
			c.h = CARD_BODY_MIN + Math.max(0, c.descLines.size() - 3) * 10;
			return;
		}
		// Описание: x = x+5+w/3, ширина 2w/3-10 (≈199 при карточке 314), первая строка y+22.
		c.descX = c.x + 5 + w / 3;
		int descW = Math.max(30, w * 2 / 3 - 10);
		c.descLines = (c.desc != null && !c.desc.isEmpty()) ? wrapText(c.desc, descW) : List.of();
		c.descY = y + 22;
		// Управление: x+10, ширина w/3-10 (≈94), по вертикали центр в области y+30..y+h-15 (≈y+35).
		int areaX = c.x + 10;
		int areaW = Math.max(30, w / 3 - 10);
		int ctrlW;
		int ctrlH;
		switch (c.kind) {
			case K_TOGGLE -> { ctrlW = 48; ctrlH = 14; }
			case K_SLIDER -> { ctrlW = 84; ctrlH = 16; } // значение 40 + зазор 4 + дорожка 40
			case K_KEY -> { ctrlW = 72; ctrlH = 16; }
			case K_BUTTON -> {
				ctrlW = Math.max(48, Math.min(areaW, font.width(c.buttonLabel == null ? "" : c.buttonLabel) + 16));
				ctrlH = 16;
			}
			case K_CHOICE -> { ctrlW = 80; ctrlH = 14; }
			case K_TEXT -> { ctrlW = Math.max(100, Math.min(220, w - 20)); ctrlH = 16; }
			default -> { ctrlW = 0; ctrlH = 0; }
		}
		c.ctrlW = ctrlW;
		c.ctrlH = ctrlH;
		if (c.kind == K_TEXT) {
			c.ctrlX = c.x + 10;
			c.ctrlY = y + 27;
			if (c.box != null) placeField(c.box, c.ctrlX, c.ctrlY, ctrlW, 16);
		} else {
			c.ctrlX = areaX + Math.max(0, (areaW - ctrlW) / 2);
			c.ctrlY = y + 35 - ctrlH / 2;
			// В узких вложенных карточках контрол может заходить правее x+5+w/3: описание начинаем после него.
			int minDescX = c.ctrlX + ctrlW + 8;
			if (!c.descLines.isEmpty() && c.descX < minDescX) {
				c.descX = minDescX;
				c.descLines = wrapText(c.desc, Math.max(30, c.x + w - 6 - c.descX));
			}
		}
		c.h = CARD_BODY_MIN + Math.max(0, c.descLines.size() - 3) * 10;
	}

	private void layoutGroup(Card c, int y) {
		c.y = y;
		c.childLayouts.clear();
		if (!c.expanded) {
			c.h = ACCORDION_H;
			return;
		}
		int cy = y + 21;
		int textW = Math.max(80, c.w - 72 - 14);
		for (TreeChild ch : c.children) {
			List<String> lines = wrapText(ch.desc, textW);
			int rowH = 8 + 10 + (lines.isEmpty() ? 0 : 2 + lines.size() * 10) + 8;
			ChildLayout l = new ChildLayout();
			l.y = cy;
			l.h = rowH;
			l.toggleX = c.x + 14;
			l.toggleY = cy + 6;
			l.labelX = c.x + 72;
			l.labelY = cy + 8;
			l.descX = c.x + 72;
			l.descY = cy + 20;
			l.descLines = lines;
			c.childLayouts.add(l);
			cy += rowH;
		}
		c.h = (cy - y) + 4;
	}

	private void layoutProvider(Card c, int y) {
		c.y = y;
		c.buttons.clear();
		if (!c.providerExpanded) {
			c.h = ACCORDION_H;
			return;
		}
		int fieldX = c.x + 86;
		int fieldW = Math.max(80, c.w - 86 - 12);
		int bodyTop = y + 26;
		boolean local = "local".equals(c.providerId);
		StyledEditBox[] boxes = local ? new StyledEditBox[]{c.provUrl, c.provModel} : new StyledEditBox[]{c.provUrl, c.provModel, c.provKey};
		for (int i = 0; i < boxes.length; i++) {
			StyledEditBox b = boxes[i];
			if (b != null) placeField(b, fieldX, bodyTop + i * 24, fieldW, 16);
		}
		int buttonsTop = bodyTop + boxes.length * 24 + 6;
		String id = c.providerId;
		boolean isActive = id != null && id.equals(activeProviderId());
		c.buttons.add(new Btn("Проверить", 1, () -> startProviderCheck(id)));
		if (!local) {
			c.buttons.add(new Btn("Очистить ключ", 3, () -> confirm("Очистить ключ API", "Удалить сохранённый ключ API для «" + providerShortTitle(id) + "»? Ключ можно ввести заново.", () -> {
				Config.ProviderPreset q = cfg.preset(id);
				if (q != null) q.apiKey = "";
				providerFlash.remove(id);
				providerFlashUntil.remove(id);
				save();
				setFlash("Ключ API очищен.");
			}, null)));
		}
		if (isActive) c.buttons.add(new Btn("Выбран", 2, () -> { }));
		else c.buttons.add(new Btn("Использовать", 2, () -> setActiveProvider(id)));

		int x0 = c.x + 12;
		int maxRight = c.x + c.w - 12;
		int gap = 6;
		int cx = x0;
		int rowY = buttonsTop;
		for (Btn b : c.buttons) {
			b.w = Math.max(48, font.width(b.label) + 16);
			b.h = 16;
			if (cx > x0 && cx + b.w > maxRight) {
				cx = x0;
				rowY += 20;
			}
			b.x = cx;
			b.y = rowY;
			cx += b.w + gap;
		}
		int btnBottom = rowY + 16;
		int statusY = btnBottom + 8;
		c.statusY = statusY;
		// Под статус резервируем две строки.
		c.h = (statusY + 20 + 6) - y;
	}

	private void updateSliderFromMouse(Card c, double mx) {
		if (c == null || c.setNum == null) return;
		int trackX = c.ctrlX + 44;
		double t = (mx - (trackX + 4)) / 32.0;
		t = Math.max(0.0, Math.min(1.0, t));
		double raw = c.min + t * (c.max - c.min);
		double stepped = c.step <= 0 ? raw : c.min + Math.round((raw - c.min) / c.step) * c.step;
		stepped = Math.max(c.min, Math.min(c.max, stepped));
		c.setNum.accept(stepped);
	}

	private int maxScroll() {
		return Math.max(0, totalH - wellH);
	}

	/** Плавная прокрутка: задать цель (колесо/драг/трек); отображаемая позиция догоняет в extractRenderState. */
	private void setScroll(int value) {
		int nv = Math.max(0, Math.min(maxScroll(), value));
		// Не сбрасываем scrollLastNano: при непрерывном колесе/драге анимация продолжает идти к новой цели.
		if (nv != scrollTarget) scrollTarget = nv;
	}

	/** Предсказуемое сглаживание прокрутки: экспонента с постоянной ~45 мс (95% за ~135 мс). */
	private void animateScroll(long now) {
		if (scroll == scrollTarget) {
			scrollLastNano = 0L;
			return;
		}
		if (scrollLastNano == 0L) {
			scrollLastNano = now;
			return;
		}
		double dt = Math.max(0.0, Math.min(0.05, (now - scrollLastNano) / 1e9));
		scrollLastNano = now;
		double diff = scrollTarget - scroll;
		double factor = 1.0 - Math.exp(-dt * 1e9 / (double) SCROLL_TAU_NANOS);
		int next;
		if (Math.abs(diff) < 1.0) {
			next = scrollTarget;
		} else {
			int step = (int) Math.round(diff * factor);
			if (step == 0) step = diff > 0 ? 1 : -1;
			next = scroll + step;
			if ((diff > 0 && next > scrollTarget) || (diff < 0 && next < scrollTarget)) next = scrollTarget;
		}
		if (next != scroll) {
			scroll = next;
			layoutContent();
		}
	}

	/** Плавный ход тумблера 0..1 по стабильному ключу (не сбрасывается при перестройке/поиске). */
	private float toggleProgress(String key, boolean on, long now) {
		float target = on ? 1f : 0f;
		ToggleAnim a = toggleAnims.get(key);
		if (a == null) {
			a = new ToggleAnim(on);
			toggleAnims.put(key, a);
			return target;
		}
		if (a.target != target) {
			a.current = toggleValue(a, now);
			a.target = target;
			a.startNano = now;
			a.durationNano = TOGGLE_DURATION_NANOS;
		}
		return toggleValue(a, now);
	}

	private static float toggleValue(ToggleAnim a, long now) {
		if (a.durationNano <= 0L || now >= a.startNano + a.durationNano) return a.target;
		float t = Math.max(0f, Math.min(1f, (now - a.startNano) / (float) a.durationNano));
		// easeInOutQuad
		float e = t < 0.5f ? 2f * t * t : 1f - (float) ((-2f * t + 2f) * (-2f * t + 2f)) / 2f;
		return a.current + (a.target - a.current) * e;
	}

	private int scrollTrackY() {
		return wellY + 5;
	}

	private int scrollTrackH() {
		return Math.max(1, wellH - 10);
	}

	private int scrollThumbH() {
		int trackH = scrollTrackH();
		if (totalH <= wellH) return trackH;
		return Math.max(16, Math.min(trackH - 2, (int) Math.round((trackH - 2) * (wellH / (double) Math.max(1, totalH)))));
	}

	private int scrollThumbY() {
		int trackY = scrollTrackY();
		int trackH = scrollTrackH();
		int thumbH = scrollThumbH();
		int max = maxScroll();
		double t = max <= 0 ? 0 : Math.max(0, Math.min(1, scroll / (double) max));
		if (totalH <= wellH) return trackY;
		return trackY + 1 + (int) Math.round((trackH - 2 - thumbH) * t);
	}

	// ---- Отрисовка ----

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		// Затемнение фона как в MoulConfig: тёплый полупрозрачный градиент.
		g.fillGradient(0, 0, width, height, 0x80101010, 0x90101010);
	}

	/** Прямоугольник в стиле MoulConfig: графит #202026, светлая грань сверху/слева (#303036), тёмная снизу/справа (#101016), тень 2 px. */
	private void drawDarkRect(GuiGraphicsExtractor g, int x, int y, int w, int h, boolean shadow) {
		if (shadow) {
			g.fill(x + w, y + 2, x + w + 2, y + h + 2, 0x70000000);
			g.fill(x + 2, y + h, x + w, y + h + 2, 0x70000000);
		}
		g.fill(x, y, x + w, y + h, Theme.PANEL);
		g.fill(x, y, x + w, y + 1, 0xFF303036);
		g.fill(x, y, x + 1, y + h, 0xFF303036);
		g.fill(x + w - 1, y + 1, x + w, y + h, 0xFF101016);
		g.fill(x + 1, y + h - 1, x + w - 1, y + h, 0xFF101016);
	}

	/** Тёмная вставка (список категорий / блок опций): фон #17171D, тёмные грани слева/сверху и светлая справа/снизу. */
	private void drawInsetBox(GuiGraphicsExtractor g, int x, int y, int w, int h, int rightBottom) {
		g.fill(x, y, x + w, y + h, 0xFF17171D);
		g.fill(x, y, x + 1, y + h, 0xFF08080E);
		g.fill(x + 1, y, x + w, y + 1, 0xFF08080E);
		g.fill(x + w - 1, y + 1, x + w, y + h, rightBottom);
		g.fill(x + 1, y + h - 1, x + w - 1, y + h, rightBottom);
	}

	private void drawBorder(GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
		g.fill(x, y, x + w, y + 1, color);
		g.fill(x, y + h - 1, x + w, y + h, color);
		g.fill(x, y, x + 1, y + h, color);
		g.fill(x + w - 1, y, x + w, y + h, color);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		long now = System.nanoTime();
		// Плавная прокрутка: отображаемая позиция догоняет цель; раскладка/клики видят актуальные координаты.
		animateScroll(now);
		boolean interactive = popup == null && keyCapture < 0;

		// Окно 500×400: графит с бевелом и тенью 2 px; без отдельной внутренней рамки.
		drawDarkRect(g, panelX, panelY, panelW, panelH, true);

		// Плашка заголовка x+4..x+xSize-5, y+5..y+25; название по центру, #A0A0A0, без тени.
		drawDarkRect(g, panelX + 4, panelY + 5, panelW - 9, 20, false);
		String head = SkyTranslateMod.VERSION + " SkyTranslate";
		int hw = font.width(head);
		g.text(font, head, panelX + (panelW - hw) / 2, panelY + 11, 0xFFA0A0A0, false);

		// Внешние панели: категории 140 px (x+4..x+144) и контент (x+149..x+panelW-5), y+29..y+panelH-5.
		drawDarkRect(g, sideOuterX, sideOuterY, sideOuterW, sideOuterH, false);
		drawDarkRect(g, conX, conY, conW, conH, false);

		// Внутренние вставки: #17171D, рамки #08080E/#28282E (категории) и #08080E/#303036 (контент).
		drawInsetBox(g, sidebarX, sidebarY, sidebarW, sidebarH, 0xFF28282E);
		drawInsetBox(g, wellX, wellY, wellW, wellH, 0xFF303036);

		drawSidebar(g, mouseX, mouseY, interactive);

		// Цветная лупа в правом верхнем углу панели контента; поле поиска — inline слева от неё.
		boolean searchActive = searchOpen || (searchQuery != null && !searchQuery.isEmpty());
		boolean magHover = interactive && inRect(mouseX, mouseY, magX - 3, magY - 2, 24, 22);
		UiDraw.magnifier(g, magX, magY, magHover, searchActive);

		// Карточки обрезаются по внутреннему блоку опций.
		g.enableScissor(wellX + 1, wellY + 1, wellX + wellW - 1, wellY + wellH - 1);
		for (Card c : cards) drawCard(g, c, mouseX, mouseY, interactive, now);
		g.disableScissor();

		drawScrollbar(g, mouseX, mouseY, interactive);
		drawToast(g);
		super.extractRenderState(g, mouseX, mouseY, delta);
		drawPopup(g, mouseX, mouseY);
	}

	private void drawSidebar(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean interactive) {
		// «Категории»: центр x+74, y+44; цвет #A368EF, без тени.
		String cap = "Категории";
		int cw = font.width(cap);
		g.text(font, cap, panelX + 74 - cw / 2, panelY + 40, Theme.ACCENT, false);

		// Скроллбар категорий слева внутри вставки: трек 5 px #101010, бегунок 3 px #303030, рисуется всегда.
		int trackX = sidebarX + 2;
		int trackY = sidebarY + 6;
		int trackH = Math.max(1, sidebarH - 12);
		g.fill(trackX, trackY, trackX + 5, trackY + trackH, 0xFF101010);
		g.fill(trackX + 1, trackY + 1, trackX + 4, trackY + trackH - 1, 0xFF303030);

		// Строки категорий: шаг 15, первый центр y+70 (текст y+66), центр x+75, невыбранный #AAAAAA.
		for (int i = 0; i < CATEGORIES.length; i++) {
			int rowTop = panelY + 62 + i * TAB_STEP;
			int textY = rowTop + 4;
			boolean active = i == category;
			String label = CATEGORIES[i];
			int lw = font.width(label);
			int tx = panelX + 75 - lw / 2;
			boolean hover = interactive && inRect(mouseX, mouseY, sidebarX, rowTop, sidebarW, TAB_STEP);
			if (active) {
				g.text(font, label, tx, textY, Theme.CYAN, false);
				g.fill(tx, textY + 10, tx + lw, textY + 11, Theme.CYAN);
			} else {
				if (hover) g.fill(sidebarX + 10, rowTop + 1, sidebarX + sidebarW - 8, rowTop + TAB_STEP - 1, 0xFF22222C);
				g.text(font, label, tx, textY, hover ? 0xFFFFFFFF : Theme.TAB_INACTIVE, false);
			}
		}
	}

	private void drawScrollbar(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean interactive) {
		int trackX = wellX + wellW - 10;
		int trackY = scrollTrackY();
		int trackH = scrollTrackH();
		g.fill(trackX, trackY, trackX + 5, trackY + trackH, 0xFF101010);
		int thumbH = scrollThumbH();
		int thumbY = scrollThumbY();
		boolean hover = interactive && inRect(mouseX, mouseY, trackX - 4, trackY, 14, trackH);
		int col = draggingScrollbar ? Theme.CYAN : (hover ? 0xFF4A4A5A : 0xFF303030);
		g.fill(trackX + 1, thumbY, trackX + 4, thumbY + thumbH, col);
	}

	/** Короткое сообщение (флеш / подсказка захвата клавиши) поверх низа блока опций; места не резервирует. */
	private void drawToast(GuiGraphicsExtractor g) {
		String msg;
		int color;
		if (keyCapture >= 0) {
			msg = "Нажмите нужную клавишу. Esc — отмена";
			color = Theme.CYAN;
		} else if (!flash.isBlank() && System.currentTimeMillis() < flashUntil) {
			msg = flash;
			color = flashColor(flash);
		} else {
			return;
		}
		String t = UiDraw.trim(font, msg, wellW - 40);
		int tw = font.width(t);
		int x = wellX + (wellW - tw) / 2;
		int y = wellY + wellH - 19;
		g.fill(x - 6, y - 4, x + tw + 6, y + 12, 0xE0101016);
		g.fill(x - 6, y - 4, x + tw + 6, y - 3, 0xFF303036);
		g.fill(x - 6, y + 11, x + tw + 6, y + 12, 0xFF101016);
		g.text(font, t, x, y, color, false);
	}

	private void drawCard(GuiGraphicsExtractor g, Card c, int mouseX, int mouseY, boolean interactive, long now) {
		if (c.y + 2 >= wellY + wellH || c.y + c.h <= wellY) return;
		if (c.kind == K_SECTION) {
			// Заголовок категории в результатах поиска: пурпурный слева + тонкая линия.
			String t = c.title;
			int tw = font.width(t);
			g.text(font, t, c.x + 4, c.y + 6, Theme.ACCENT, false);
			g.fill(c.x + 4 + tw + 8, c.y + 10, c.x + c.w - 4, c.y + 11, Theme.SECTION_LINE);
			return;
		}

		// Карточка MoulConfig: #202026, светлая грань #303036 сверху/слева, тёмная #101016 снизу/справа, тень 2 px.
		g.fill(c.x + c.w, c.y + 2, c.x + c.w + 2, c.y + c.h + 2, 0x70000000);
		g.fill(c.x + 2, c.y + c.h, c.x + c.w, c.y + c.h + 2, 0x70000000);
		g.fill(c.x, c.y, c.x + c.w, c.y + c.h, Theme.CARD);
		g.fill(c.x, c.y, c.x + c.w, c.y + 1, 0xFF303036);
		g.fill(c.x, c.y, c.x + 1, c.y + c.h, 0xFF303036);
		g.fill(c.x + c.w - 1, c.y + 1, c.x + c.w, c.y + c.h, 0xFF101016);
		g.fill(c.x + 1, c.y + c.h - 1, c.x + c.w - 1, c.y + c.h, 0xFF101016);

		boolean inWell = interactive && inRect(mouseX, mouseY, wellX, wellY, wellW, wellH);
		if (c.kind == K_ACCORDION) {
			boolean hover = inWell && inRect(mouseX, mouseY, c.x, c.y, c.w, c.h);
			if (hover) g.fill(c.x + 1, c.y + 1, c.x + c.w - 1, c.y + c.h - 1, 0xFF25252F);
			UiDraw.triangle(g, c.x + 6, c.y + 6, 8, c.expanded, 0xFFFFFFFF);
			g.text(font, UiDraw.trim(font, c.title, c.w - 24), c.x + 18, c.y + 6, hover ? 0xFFE0E0E0 : 0xFFC0C0C0, false);
			return;
		}
		if (c.kind == K_GROUP) {
			drawGroup(g, c, mouseX, mouseY, inWell, now);
			return;
		}
		if (c.kind == K_PROVIDER) {
			drawProvider(g, c, mouseX, mouseY, inWell);
			return;
		}

		// Заголовок по центру (центр y+10 → текст y+6), #E0E0E0 с тенью; разделитель y+16 #404040.
		String t = UiDraw.trim(font, c.title, c.w - 10);
		g.text(font, t, c.x + (c.w - font.width(t)) / 2, c.y + 6, 0xFFE0E0E0, true);
		g.fill(c.x + 10, c.y + 16, c.x + c.w - 10, c.y + 17, 0xFF404040);

		if (c.kind == K_INFO) {
			drawLines(g, c.descLines, c.descX, c.descY, 0xFFC0C0C0);
			return;
		}

		boolean hover = inWell && inRect(mouseX, mouseY, c.ctrlX - 3, c.ctrlY - 3, c.ctrlW + 6, c.ctrlH + 6);
		switch (c.kind) {
			case K_TOGGLE -> UiDraw.toggleAnimated(g, c.ctrlX, c.ctrlY, hover,
					toggleProgress("t:" + c.title, c.getBool != null && c.getBool.getAsBoolean(), now));
			case K_SLIDER -> {
				boolean dragging = draggingSlider == c;
				int trackX = c.ctrlX + 44;
				boolean slHover = inWell && inRect(mouseX, mouseY, trackX - 4, c.ctrlY - 2, 48, 20);
				double v = c.getNum == null ? c.min : c.getNum.getAsDouble();
				double tt = (v - c.min) / Math.max(1e-9, c.max - c.min);
				String val = c.fmt == null ? "" : c.fmt.apply(v);
				String vt = UiDraw.trim(font, val, 40);
				g.text(font, vt, c.ctrlX + 40 - font.width(vt), c.ctrlY + 4, (slHover || dragging) ? 0xFFE0E0E0 : 0xFFC0C0C0, false);
				UiDraw.sliderTrack(g, trackX, c.ctrlY, 40, tt, slHover, dragging);
			}
			case K_BUTTON -> UiDraw.classicButton(g, font, c.ctrlX, c.ctrlY, c.ctrlW, 16, c.buttonLabel, hover);
			case K_CHOICE -> {
				String cur = c.getStr == null ? "" : c.getStr.get();
				int idx = 0;
				for (int i = 0; i < c.choiceValues.length; i++) {
					if (c.choiceValues[i].equalsIgnoreCase(cur == null ? "" : cur)) {
						idx = i;
						break;
					}
				}
				String lab = c.choiceLabels.length == 0 ? "" : c.choiceLabels[Math.min(idx, c.choiceLabels.length - 1)];
				g.fill(c.ctrlX, c.ctrlY, c.ctrlX + 80, c.ctrlY + 14, hover ? 0xFF26262E : 0xFF202026);
				g.fill(c.ctrlX, c.ctrlY, c.ctrlX + 80, c.ctrlY + 1, 0xFFFFFFFF);
				g.fill(c.ctrlX, c.ctrlY + 13, c.ctrlX + 80, c.ctrlY + 14, 0xFFFFFFFF);
				g.fill(c.ctrlX, c.ctrlY, c.ctrlX + 1, c.ctrlY + 14, 0xFFFFFFFF);
				g.fill(c.ctrlX + 79, c.ctrlY, c.ctrlX + 80, c.ctrlY + 14, 0xFFFFFFFF);
				g.text(font, UiDraw.trim(font, lab, 80 - 18), c.ctrlX + 3, c.ctrlY + 3, 0xFFA0A0A0, false);
				UiDraw.triangle(g, c.ctrlX + 80 - 10, c.ctrlY + 4, 6, true, 0xFFD0D0D0);
			}
			case K_KEY -> {
				boolean capturing = keyCapture == c.keyType;
				int code = capturing ? 0 : keyCodeFor(c.keyType);
				String name = capturing ? "Нажмите…" : keyDisplay(c.keyType, code);
				UiDraw.classicButton(g, font, c.ctrlX, c.ctrlY, c.ctrlW, 16, name, hover && !capturing);
			}
			default -> { }
		}
		drawLines(g, c.descLines, c.descX, c.descY, 0xFFC0C0C0);
	}

	private void drawLines(GuiGraphicsExtractor g, List<String> lines, int x, int y, int color) {
		if (lines == null) return;
		int yy = y;
		for (String line : lines) {
			if (line != null && !line.isEmpty()) g.text(font, line, x, yy, color, false);
			yy += 10;
		}
	}

	private void drawGroup(GuiGraphicsExtractor g, Card c, int mouseX, int mouseY, boolean inWell, long now) {
		boolean headerHover = inWell && inRect(mouseX, mouseY, c.x, c.y, c.w, 20);
		if (headerHover) g.fill(c.x + 1, c.y + 1, c.x + c.w - 1, c.y + 19, 0xFF25252F);
		UiDraw.triangle(g, c.x + 6, c.y + 6, 8, c.expanded, 0xFFFFFFFF);
		String t = UiDraw.trim(font, c.title, c.w - 90);
		g.text(font, t, c.x + 18, c.y + 6, headerHover ? 0xFFE0E0E0 : 0xFFC0C0C0, false);
		int enabled = 0;
		for (TreeChild ch : c.children) if (ch.get != null && ch.get.getAsBoolean()) enabled++;
		String cnt = enabled + " / " + c.children.size();
		g.text(font, cnt, c.x + c.w - 10 - font.width(cnt), c.y + 6, 0xFF8A8A98, false);
		if (!c.expanded) return;
		g.fill(c.x + 10, c.y + 20, c.x + c.w - 10, c.y + 21, 0xFF404040);
		for (int i = 0; i < c.childLayouts.size() && i < c.children.size(); i++) {
			ChildLayout l = c.childLayouts.get(i);
			TreeChild ch = c.children.get(i);
			boolean rowHover = inWell && inRect(mouseX, mouseY, c.x + 6, l.y, c.w - 12, l.h);
			if (rowHover) g.fill(c.x + 6, l.y, c.x + c.w - 6, l.y + l.h, 0xFF262630);
			boolean tHover = inWell && inRect(mouseX, mouseY, l.toggleX - 4, l.toggleY - 4, 56, 24);
			UiDraw.toggleAnimated(g, l.toggleX, l.toggleY, tHover,
					toggleProgress("g:" + c.groupId + ":" + ch.label, ch.get != null && ch.get.getAsBoolean(), now));
			g.text(font, ch.label, l.labelX, l.labelY, rowHover ? 0xFFFFFFFF : 0xFFE0E0E0, false);
			drawLines(g, l.descLines, l.descX, l.descY, 0xFFC0C0C0);
			if (i < c.childLayouts.size() - 1) g.fill(c.x + 14, l.y + l.h - 1, c.x + c.w - 14, l.y + l.h, 0xFF2B2B35);
		}
	}

	private void drawProvider(GuiGraphicsExtractor g, Card c, int mouseX, int mouseY, boolean inWell) {
		boolean active = c.providerId != null && c.providerId.equals(activeProviderId());
		boolean headerHover = inWell && inRect(mouseX, mouseY, c.x, c.y, c.w, 20);
		if (headerHover) g.fill(c.x + 1, c.y + 1, c.x + c.w - 1, c.y + 19, 0xFF25252F);
		UiDraw.triangle(g, c.x + 6, c.y + 6, 8, c.providerExpanded, 0xFFFFFFFF);
		String t = UiDraw.trim(font, c.title, c.w - 100);
		g.text(font, t, c.x + 18, c.y + 6, headerHover ? 0xFFE0E0E0 : 0xFFC0C0C0, false);
		if (active) {
			String tag = "Активен";
			g.text(font, tag, c.x + c.w - 10 - font.width(tag), c.y + 6, Theme.CYAN, false);
		}
		if (!c.providerExpanded) return;
		g.fill(c.x + 10, c.y + 20, c.x + c.w - 10, c.y + 21, 0xFF404040);
		int bodyTop = c.y + 26;
		boolean local = "local".equals(c.providerId);
		String[] labels = local ? new String[]{"Адрес API", "Модель"} : new String[]{"Адрес API", "Модель", "Ключ API"};
		for (int i = 0; i < labels.length; i++) {
			g.text(font, labels[i], c.x + 12, bodyTop + i * 24 + 4, 0xFFC0C0C0, false);
		}
		for (Btn b : c.buttons) {
			boolean hov = inWell && inRect(mouseX, mouseY, b.x, b.y, b.w, b.h);
			UiDraw.classicButton(g, font, b.x, b.y, b.w, b.h, b.label, hov);
		}
		String st = c.statusText == null || c.statusText.isBlank() ? (local ? "Сервер не проверен" : "Ключ не задан") : c.statusText;
		List<String> sl = wrapText("Статус: " + st, c.w - 24);
		if (sl.size() > 2) {
			sl = new ArrayList<>(sl.subList(0, 2));
			sl.set(1, UiDraw.trim(font, sl.get(1) + "…", c.w - 24));
		}
		drawLines(g, sl, c.x + 12, c.statusY, statusColor(st));
	}

	private void drawPopup(GuiGraphicsExtractor g, int mouseX, int mouseY) {
		if (popup == null) return;
		int h = popup.items.size() * 18 + 6;
		drawDarkRect(g, popup.x, popup.y, popup.w, h, true);
		for (int i = 0; i < popup.items.size(); i++) {
			PopupItem it = popup.items.get(i);
			int iy = popup.y + 3 + i * 18;
			boolean hover = inRect(mouseX, mouseY, popup.x, iy, popup.w, 18);
			if (hover) {
				g.fill(popup.x + 1, iy, popup.x + popup.w - 1, iy + 18, 0xFF2C2C3A);
				g.fill(popup.x + 1, iy, popup.x + 3, iy + 18, it.danger ? Theme.RED : Theme.CYAN);
			}
			int tc = it.danger ? (hover ? 0xFFFFB3B9 : 0xFFFF9AA2) : (it.selected ? Theme.CYAN : (hover ? 0xFFFFFFFF : 0xFFE6E6EC));
			g.text(font, it.label, popup.x + 12, iy + 5, tc, false);
			if (it.selected) g.fill(popup.x + popup.w - 12, iy + 7, popup.x + popup.w - 8, iy + 11, Theme.CYAN);
		}
	}

	// ---- Ввод ----

	private static boolean inRect(double mx, double my, int x, int y, int w, int h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
		double mx = event.x();
		double my = event.y();
		int button = event.button();

		if (popup != null) {
			if (button == 1) {
				int idx = popupIndexAt(mx, my);
				if (idx >= 0) {
					PopupItem it = popup.items.get(idx);
					popup = null;
					if (it.action != null) it.action.run();
				} else {
					popup = null;
				}
			} else {
				popup = null;
			}
			return true;
		}
		if (keyCapture >= 0) return true;

		// Поле поиска: ЛКМ — фокус/курсор, ПКМ — очистить (фокус остаётся).
		if (searchBox != null && searchBox.visible && searchBox.contains(mx, my)) {
			if (button == 3) {
				clearSearchKeepFocus();
				return true;
			}
			if (button == 1) {
				searchOpen = true;
				positionSearchBox();
				return super.mouseClicked(event, doubled);
			}
			return true;
		}
		for (StyledEditBox b : contentFields) {
			if (b.visible && b.contains(mx, my)) {
				if (button == 1) return super.mouseClicked(event, doubled);
				return true;
			}
		}
		if (getFocused() != null) setFocused(null);
		// Потеря фокуса при пустом запросе прячет inline-поле; непустой запрос оставляет результаты.
		if (searchOpen && (searchQuery == null || searchQuery.isEmpty())) {
			searchOpen = false;
			positionSearchBox();
		}

		// Лупа: ЛКМ — фокус на поиск, ПКМ — очистить и закрыть.
		if (inRect(mx, my, magX - 3, magY - 2, 24, 22)) {
			if (button == 3) clearSearchAndClose();
			else if (button == 1) focusSearch();
			return true;
		}
		if (button != 1) return true;

		// Вкладки слева: шаг 15, первый центр y+70 (строка с y+62).
		if (inRect(mx, my, sidebarX, sidebarY, sidebarW, sidebarH)) {
			int startY = panelY + 62;
			if (my >= startY) {
				int idx = (int) Math.floor((my - startY) / (double) TAB_STEP);
				if (idx >= 0 && idx < CATEGORIES.length) {
					selectCategory(idx);
					return true;
				}
			}
			return true;
		}

		// Полоса прокрутки
		if (totalH > wellH && inRect(mx, my, wellX + wellW - 18, wellY, 18, wellH)) {
			int trackY = scrollTrackY() + 1;
			int trackH = Math.max(1, scrollTrackH() - 2);
			int thumbH = scrollThumbH();
			int thumbY = scrollThumbY();
			if (my >= thumbY && my < thumbY + thumbH) {
				draggingScrollbar = true;
				scrollbarDragOffset = (int) my - thumbY;
			} else {
				double t = (my - trackY - thumbH / 2.0) / Math.max(1, trackH - thumbH);
				draggingScrollbar = true;
				scrollbarDragOffset = thumbH / 2;
				setScroll((int) Math.round(Math.max(0.0, Math.min(1.0, t)) * maxScroll()));
			}
			return true;
		}

		// Содержимое
		if (inRect(mx, my, wellX, wellY, wellW, wellH)) {
			for (Card c : cards) {
				if (handleCardClick(c, mx, my)) return true;
			}
		}
		return true;
	}

	private boolean handleCardClick(Card c, double mx, double my) {
		if (c.kind == K_SECTION || c.kind == K_INFO) return false;
		if (c.kind == K_ACCORDION) {
			if (inRect(mx, my, c.x, c.y, c.w, c.h)) {
				if (expandedAccordions.contains(c.accordionId)) expandedAccordions.remove(c.accordionId);
				else expandedAccordions.add(c.accordionId);
				rebuildContent();
				return true;
			}
			return false;
		}
		if (c.kind == K_GROUP) {
			if (inRect(mx, my, c.x, c.y, c.w, 20)) {
				boolean open = !c.expanded;
				c.expanded = open;
				if (open) expandedGroups.add(c.groupId);
				else expandedGroups.remove(c.groupId);
				layoutContent();
				return true;
			}
			if (c.expanded) {
				for (int i = 0; i < c.childLayouts.size() && i < c.children.size(); i++) {
					ChildLayout l = c.childLayouts.get(i);
					if (inRect(mx, my, c.x + 8, l.y, c.w - 16, l.h)) {
						TreeChild ch = c.children.get(i);
						boolean cur = ch.get != null && ch.get.getAsBoolean();
						if (!cur && ch.confirmOnEnable) {
							confirm(ch.confirmTitle, ch.confirmMessage,
									() -> {
										ch.set.accept(true);
										save();
										setFlash("Сообщения игроков теперь переводятся.");
									},
									() -> {
										ch.set.accept(false);
										save();
										setFlash("Сообщения игроков остаются без перевода.");
									});
						} else {
							ch.set.accept(!cur);
							save();
						}
						return true;
					}
				}
			}
			return false;
		}
		if (c.kind == K_PROVIDER) {
			if (inRect(mx, my, c.x, c.y, c.w, 20)) {
				expandedProvider = c.providerExpanded ? null : c.providerId;
				rebuildContent();
				return true;
			}
			if (c.providerExpanded) {
				for (Btn b : c.buttons) {
					if (inRect(mx, my, b.x, b.y, b.w, b.h)) {
						if (b.action != null) b.action.run();
						return true;
					}
				}
			}
			return false;
		}
		if (c.kind == K_TOGGLE) {
			if (inRect(mx, my, c.ctrlX - 4, c.ctrlY - 4, c.ctrlW + 8, c.ctrlH + 8)) {
				boolean cur = c.getBool != null && c.getBool.getAsBoolean();
				if (!cur && c.confirmOnEnable) {
					confirm(c.confirmTitle, c.confirmMessage,
							() -> {
								c.setBool.accept(true);
								save();
								setFlash("Нейросетевой перевод включён.");
							},
							() -> {
								c.setBool.accept(false);
								save();
								setFlash("Нейросетевой перевод выключен.");
							});
				} else {
					c.setBool.accept(!cur);
					save();
				}
				return true;
			}
			return false;
		}
		if (c.kind == K_SLIDER) {
			if (inRect(mx, my, c.ctrlX + 40, c.ctrlY - 2, 48, c.ctrlH + 4)) {
				draggingSlider = c;
				updateSliderFromMouse(c, mx);
				save();
				return true;
			}
			return false;
		}
		if (c.kind == K_BUTTON) {
			if (inRect(mx, my, c.ctrlX, c.ctrlY, c.ctrlW, 16)) {
				if (c.action != null) c.action.run();
				return true;
			}
			return false;
		}
		if (c.kind == K_CHOICE) {
			if (inRect(mx, my, c.ctrlX, c.ctrlY, 80, 14)) {
				openChoiceMenu(c);
				return true;
			}
			return false;
		}
		if (c.kind == K_KEY) {
			if (inRect(mx, my, c.ctrlX, c.ctrlY, c.ctrlW, 16)) {
				openKeyMenu(c);
				return true;
			}
			return false;
		}
		return false;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
		if (draggingSlider != null) {
			updateSliderFromMouse(draggingSlider, event.x());
			save();
			return true;
		}
		if (draggingScrollbar) {
			int trackY = scrollTrackY() + 1;
			int trackH = Math.max(1, scrollTrackH() - 2);
			int thumbH = scrollThumbH();
			double t = (event.y() - trackY - scrollbarDragOffset) / Math.max(1, trackH - thumbH);
			setScroll((int) Math.round(Math.max(0.0, Math.min(1.0, t)) * maxScroll()));
			return true;
		}
		return super.mouseDragged(event, dragX, dragY);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		boolean was = draggingSlider != null || draggingScrollbar;
		if (draggingSlider != null) {
			draggingSlider = null;
			save();
		}
		draggingScrollbar = false;
		boolean sup = super.mouseReleased(event);
		return was || sup;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (popup != null || keyCapture >= 0) return true;
		if (inRect(mouseX, mouseY, wellX, wellY, wellW, wellH)) {
			int step = (int) Math.round(scrollY * 24);
			if (step != 0) setScroll(scrollTarget - step);
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		int key = event.key();
		if (keyCapture >= 0) {
			if (key == InputConstants.KEY_ESCAPE) {
				keyCapture = -1;
				return true;
			}
			int type = keyCapture;
			keyCapture = -1;
			if (key > 0) assignKey(type, key);
			return true;
		}
		if (popup != null) {
			if (key == InputConstants.KEY_ESCAPE) {
				popup = null;
			}
			// Пока открыто меню выбора, клавиатура не должна менять фокус и вводить текст в поля.
			return true;
		}
		if (event.hasControlDown() && key == InputConstants.KEY_F) {
			focusSearch();
			return true;
		}
		if (key == InputConstants.KEY_ESCAPE && (searchOpen || searching())) {
			clearSearchAndClose();
			return true;
		}
		if (key == InputConstants.KEY_RETURN) {
			save();
			if (getFocused() != null) {
				setFocused(null);
				return true;
			}
			return super.keyPressed(event);
		}
		return super.keyPressed(event);
	}
}
