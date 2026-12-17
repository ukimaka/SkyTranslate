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
	private static final String[] PROVIDER_IDS = {"gemini", "grok", "chatgpt", "deepseek", "openrouter", "custom"};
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

	// Геометрия
	private static final int CARD_PAD = 16;
	private static final int CARD_BODY_TOP = 26;
	private static final int CARD_BOTTOM = 8;
	private static final int CARD_GAP = 8;
	private static final int SECTION_H = 24;
	private static final int HEADER_H = 22;
	private static final int FOOTER_H = 26;

	private final SkyTranslateClient client;
	private final Config cfg;
	private int category;
	private int scroll;
	private int totalH;
	private String flash = "";
	private long flashUntil = 0L;

	private int panelX, panelY, panelW, panelH;
	private int innerX, innerY, innerW, innerH;
	private int sidebarX, sidebarY, sidebarW, sidebarH;
	private int bodyTop, footerTop, bodyBottom;
	private int contentX, contentW;
	private int wellX, wellY, wellW, wellH;
	private int cardX, cardW;
	private int magX, magY;
	private int doneX, doneY;
	private static final int DONE_W = 88;
	private static final int DONE_H = 20;

	private final List<Card> cards = new ArrayList<>();
	private final List<StyledEditBox> contentFields = new ArrayList<>();
	private final Set<String> expandedGroups = new HashSet<>(List.of(GROUP_IDS));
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

		searchBox = new StyledEditBox(font, 0, 0, 120, 20, Component.empty());
		searchBox.setMaxLength(80);
		searchBox.setHint(Component.literal("Поиск по настройкам…"));
		searchBox.setValue(searchQuery == null ? "" : searchQuery);
		searchBox.setResponder(v -> {
			searchQuery = v == null ? "" : v;
			if (!suppressSearchRebuild && category >= 0) rebuildContent();
		});
		searchBox.visible = searchOpen;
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
		int maxW = Math.max(320, width - 12);
		panelW = Math.min(maxW, 900);
		if (panelW > width - 4) panelW = width - 4;
		int maxH = Math.max(240, height - 12);
		panelH = Math.min(maxH, 560);
		if (panelH > height - 4) panelH = height - 4;
		panelX = (width - panelW) / 2;
		panelY = (height - panelH) / 2;

		innerX = panelX + 4;
		innerY = panelY + 4;
		innerW = panelW - 8;
		innerH = panelH - 8;

		bodyTop = innerY + HEADER_H + 4;
		footerTop = innerY + innerH - FOOTER_H;
		bodyBottom = footerTop - 4;

		sidebarX = innerX + 8;
		sidebarY = bodyTop;
		sidebarW = Math.max(116, Math.min(176, Math.round(panelW * 0.23f)));
		sidebarH = Math.max(40, bodyBottom - bodyTop);

		contentX = sidebarX + sidebarW + 12;
		int contentRight = innerX + innerW - 8;
		contentW = Math.max(120, contentRight - contentX);

		wellX = contentX - 4;
		wellW = contentW + 8;
		wellY = bodyTop + 26;
		wellH = Math.max(40, bodyBottom - wellY);

		// Карточки с тенью-рамкой 4–5 px; слева отступ до рамки панели, справа — полоса прокрутки.
		cardX = wellX + 15;
		cardW = Math.max(140, wellW - 40);

		magX = contentX + contentW - 18;
		magY = bodyTop + 4;

		doneX = innerX + innerW - 12 - DONE_W;
		doneY = footerTop + (FOOTER_H - DONE_H) / 2;
	}

	private int tabHeight() {
		return Math.max(13, Math.min(24, (sidebarH - 40) / CATEGORIES.length));
	}

	private void positionSearchBox() {
		if (searchBox == null) return;
		placeField(searchBox, contentX, bodyTop + 3, Math.max(100, contentW - 28), 20);
		searchBox.visible = searchOpen;
	}

	// ---- Сборка содержимого ----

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
		switch (category) {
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
		List<Card> keep = new ArrayList<>();
		for (int i = 0; i < cards.size(); i++) {
			Card c = cards.get(i);
			if (c.kind == K_SECTION) {
				boolean any = false;
				for (int j = i + 1; j < cards.size() && cards.get(j).kind != K_SECTION; j++) {
					if (cardMatches(cards.get(j), q)) { any = true; break; }
				}
				if (any) keep.add(c);
			} else if (cardMatches(c, q)) {
				keep.add(c);
			}
		}
		if (keep.isEmpty()) {
			Card c = new Card();
			c.kind = K_INFO;
			c.title = "Ничего не найдено";
			c.desc = "По запросу «" + searchQuery.trim() + "» ничего нет. Измените запрос или откройте другую вкладку.";
			keep.add(c);
		}
		cards.clear();
		cards.addAll(keep);
	}

	private boolean cardMatches(Card c, String q) {
		StringBuilder b = new StringBuilder();
		b.append(c.title).append(' ').append(c.desc).append(' ').append(c.searchExtra).append(' ').append(c.buttonLabel);
		if (c.kind == K_GROUP) {
			for (TreeChild ch : c.children) b.append(' ').append(ch.label).append(' ').append(ch.desc);
		}
		if (c.kind == K_CHOICE) {
			for (String l : c.choiceLabels) b.append(' ').append(l);
		}
		return b.toString().toLowerCase(Locale.ROOT).contains(q);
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
		c.box = createField(maxLen, safe(get == null ? "" : get.get()), hint, 20, set);
		cards.add(c);
		return c;
	}

	private Card group(String id, String title, TreeChild... children) {
		Card c = new Card();
		c.kind = K_GROUP;
		c.groupId = id;
		c.title = title;
		c.children = List.of(children);
		c.expanded = expandedGroups.contains(id);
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
		box.setValue(value == null ? "" : value);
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
		int iw = Math.max(20, w - 12);
		b.setX(x + 6);
		b.setY(y);
		b.setWidth(iw);
		b.setHeight(h);
		b.setOuterRect(x, y, w, h);
	}

	// ---- Вкладка «Основное» ----

	private void buildGeneral() {
		toggle("Включить мод", "", () -> cfg.enabled, v -> cfg.enabled = v);
		toggle("Показывать непроверенные переводы", "Показывать записи базы, ещё не прошедшие проверку. Обычно они скрыты.", () -> cfg.showReview, v -> cfg.showReview = v);
		section("Клавиши");
		key("Меню настроек", "", 0);
		key("Глубокий перевод", deepKeyDescription(), 1);
		key("Alt — показать оригинал", "", 2);
		section("Сброс");
		button("Сбросить настройки", "Вернуть все настройки к значениям по умолчанию. Ключи API, кэш, база, глоссарий и ручные правки сохранятся.", "Сбросить", 3, 104, () -> confirm("Сброс настроек", "Сбросить настройки мода к значениям по умолчанию?", () -> {
			client.resetConfigToDefaults();
			setFlash("Настройки сброшены к значениям по умолчанию.");
		}, null));
	}

	private String deepKeyDescription() {
		int code = client.deepKeyCode();
		String key = code <= 0 ? "" : KeyNames.keyName(code);
		String start = key.isEmpty()
				? "Клавиша не назначена. Назначьте её кнопкой «Изменить»: нейросеть переведёт название и описание предмета с контекстом вики, разберёт термины и пояснит механику."
				: "Наведите курсор на предмет и нажмите " + key + ": нейросеть переведёт название и описание предмета с контекстом вики, разберёт термины и пояснит механику.";
		return start + " В открытом чате — Alt и эта же клавиша. Работает при включённом нейросетевом переводе.";
	}

	// ---- Вкладка «Группы перевода» ----

	private void buildGroups() {
		info("Что переводить", "Выключенная группа полностью отключает перевод: нейросеть, база и ручные правки для неё не применяются.");
		group("items", "Предметы",
				tc("Название", "Имена предметов в подсказках, меню, аукционе и других окнах.", () -> cfg.groups.itemNames, v -> cfg.groups.itemNames = v),
				tc("Характеристики", "Характеристики (статы) предметов: сила, защита, бонусы и прочие числа в описании.", () -> cfg.groups.itemStats, v -> cfg.groups.itemStats = v),
				tc("Описание", "Текстовое описание предмета под характеристиками: механика, условия, подсказки.", () -> cfg.groups.itemLore, v -> cfg.groups.itemLore = v),
				tc("Способности", "Названия и описания способностей предметов и оружия.", () -> cfg.groups.abilities, v -> cfg.groups.abilities = v));
		group("chat", "Чат",
				tc("Сообщения NPC", "Реплики NPC, квестовые диалоги и подсказки.", () -> cfg.groups.npcDialogue, v -> cfg.groups.npcDialogue = v),
				tcConfirm("Сообщения игроков", "Текст, который пишут игроки в чате. При включении он отправляется провайдеру нейросети.", () -> cfg.groups.playerMessages, v -> cfg.groups.playerMessages = v,
						"Сообщения игроков", "Перевод сообщений игроков отправляет их текст провайдеру нейросети. Продолжить?"),
				tc("Системные сообщения", "Объявления сервера, награды, предупреждения и служебные строки.", () -> cfg.groups.systemMessages, v -> cfg.groups.systemMessages = v));
		group("entities", "Сущности",
				tc("Имена мобов", "Имена мобов. Ники игроков не переводятся.", () -> cfg.groups.mobs, v -> cfg.groups.mobs = v),
				tc("Имена NPC", "Имена NPC и голограмм над ними. Ники игроков не переводятся.", () -> cfg.groups.npcs, v -> cfg.groups.npcs = v));
		group("other", "Другое",
				tc("Переводить меню других модов", "Строки меню сторонних модов, в том числе Custom Scoreboard.", () -> cfg.groups.otherModsMenus, v -> cfg.groups.otherModsMenus = v),
				tc("Названия контейнеров меню", "Заголовки сундуков, инвентарей и других контейнеров.", () -> cfg.groups.containerTitles, v -> cfg.groups.containerTitles = v),
				tc("Босс-бар", "Название и текст полосы босса вверху экрана.", () -> cfg.groups.bossBar, v -> cfg.groups.bossBar = v),
				tc("Таблички", "Текст на табличках в мире. Текст, введённый игроком, не переводится.", () -> cfg.groups.signs, v -> cfg.groups.signs = v),
				tc("Названия локаций", "Названия локаций в интерфейсе. Если выключено, они не переводятся даже в scoreboard.", () -> cfg.groups.locations, v -> cfg.groups.locations = v));
	}

	// ---- Вкладка «Нейросеть» ----

	private void buildNeural() {
		Config.Providers providers = ensureProviders();
		String active = activeProviderId();
		if (!providersInitialized) {
			providersInitialized = true;
			expandedProvider = providerExists(active) ? active : "gemini";
		}
		if (expandedProvider != null && !providerExists(expandedProvider)) expandedProvider = null;

		toggleConfirm("Включить Нейросетевой перевод",
				"Ручные переводы из базы и уже сохранённые переводы из кэша остаются; нейросеть переводит то, чего нет в базе и кэше. Если выключено, новые запросы к нейросети не отправляются.",
				() -> cfg.llmEnabled, v -> cfg.llmEnabled = v,
				"Включить нейросетевой перевод?", "Автоматический перевод нейросетью может быть плохого качества. Продолжить?");

		section("Провайдеры");
		for (String id : PROVIDER_IDS) buildProviderCard(id);

		section("Глубокая настройка");
		slider("Температура", "Насколько свободно нейросеть выбирает формулировки: меньше — стабильнее, больше — разнообразнее. Рекомендуется 0,2.", 0, 1, 0.05,
				() -> cfg.provider.temperature, v -> cfg.provider.temperature = v,
				v -> String.format(Locale.ROOT, "%.2f", v).replace('.', ','));
		slider("Токенов на ответ", "Максимальная длина ответа нейросети в токенах.", 256, 4096, 64,
				() -> cfg.provider.maxTokens, v -> cfg.provider.maxTokens = (int) Math.round(v),
				v -> String.valueOf((int) Math.round(v)));
		slider("Запросов в день", "Сколько запросов к нейросети разрешено за сутки. 0 — без ограничений; после исчерпания лимита мод работает по базе и кэшу.", 0, 2000, 50,
				() -> cfg.provider.dailyRequests, v -> cfg.provider.dailyRequests = (int) Math.round(v),
				v -> { int n = (int) Math.round(v); return n == 0 ? "без ограничений" : String.valueOf(n); });
		slider("Токенов в день", "Суммарный расход токенов за сутки: запрос и ответ. 0 — без ограничений.", 0, 4_000_000, 100_000,
				() -> cfg.provider.dailyTokens, v -> cfg.provider.dailyTokens = (int) Math.round(v),
				v -> { int n = (int) Math.round(v); return n == 0 ? "без ограничений" : String.format(Locale.ROOT, "%,d", n).replace(',', ' '); });
		slider("Размер очереди", "Сколько задач перевода может ждать в очереди одновременно.", 8, 256, 8,
				() -> cfg.limits.maxQueue, v -> cfg.limits.maxQueue = (int) Math.round(v),
				v -> String.valueOf((int) Math.round(v)));
		slider("Строк в запросе", "Максимум строк в одном запросе к нейросети.", 1, 60, 1,
				() -> cfg.limits.maxBatchItems, v -> cfg.limits.maxBatchItems = (int) Math.round(v),
				v -> String.valueOf((int) Math.round(v)));
		slider("Символов в запросе", "Максимум символов в одном запросе к нейросети.", 500, 12000, 250,
				() -> cfg.limits.maxBatchChars, v -> cfg.limits.maxBatchChars = (int) Math.round(v),
				v -> String.valueOf((int) Math.round(v)));
		info("Стиль и agents.md", "Файл: " + client.configDir().resolve("agents.md") + ". Если создать этот файл, его текст добавляется к системному указанию для нейросети: стиль перевода, обращение, предпочтения. Перечитывается при запуске и после обновления базы.");

		section("Вики-контекст");
		toggle("Использовать вики", "Брать выдержки из hypixelskyblock.minecraft.wiki для глубокого перевода (H).", () -> cfg.wiki.enabled, v -> cfg.wiki.enabled = v);
		choice("Режим вики", "Автоматически — выдержки добавляются к переводу описаний и диалогов; по запросу — только к глубокому переводу; всегда — ко всем переводам; выключено — вики не используется.", 150,
				new String[]{"Автоматически", "По запросу", "Всегда", "Выключено"},
				new String[]{"AUTO", "ON_DEMAND", "ALWAYS", "OFF"},
				() -> cfg.wiki.mode, v -> cfg.wiki.mode = v);
		slider("Статей вики", "Сколько статей вики добавлять в контекст глубокого перевода.", 1, 4, 1,
				() -> cfg.wiki.maxPages, v -> cfg.wiki.maxPages = (int) Math.round(v),
				v -> String.valueOf((int) Math.round(v)));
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
		c.searchExtra = "провайдер нейросеть адрес api модель ключ api проверить подключение очистить ключ использовать выбран статус "
				+ safe(p.baseUrl) + " " + safe(p.model);
		c.providerExpanded = id.equals(expandedProvider);
		if (c.providerExpanded) {
			String keyHint = client.providerHasKey(id) ? "Ключ сохранён; введите новый" : "Вставьте ключ API";
			c.provUrl = createField(300, safe(p.baseUrl), "https://…", 20, v -> {
				Config.ProviderPreset q = cfg.preset(id);
				if (q != null) q.baseUrl = v == null ? "" : v.trim();
			});
			c.provModel = createField(120, safe(p.model), "Название модели", 20, v -> {
				Config.ProviderPreset q = cfg.preset(id);
				if (q != null) q.model = v == null ? "" : v.trim();
			});
			c.provKey = createField(256, "", keyHint, 20, v -> {
				Config.ProviderPreset q = cfg.preset(id);
				if (q != null && v != null && !v.isBlank()) q.apiKey = v.trim();
			});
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
			return s == null || s.isBlank() ? "Ключ не задан" : s;
		} catch (Throwable t) {
			return "Ключ не задан";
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
		return 0xFFBFC0CA;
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
		button("Очистить автоматические переводы", "Удалить автоматические переводы нейросети из кэша. Ручные правки, база и глоссарий остаются. При следующем показе строки будут переведены заново.", "Очистить", 3, 104,
				() -> confirm("Очистить автоматические переводы", "Удалить все автоматические переводы нейросети из кэша?", () -> {
					try {
						client.store().clearAuto();
						setFlash("Автоматические переводы очищены.");
					} catch (Throwable e) {
						setFlash("Не удалось очистить кэш: " + e.getMessage());
					}
				}, null));
		button("Экспорт кэша", "Сохранить все переводы и ручные правки в JSON-файл в каталоге skytranslate/exports (резервная копия или перенос).", "Экспорт", 0, 104, () -> {
			try {
				Path dir = client.gameDir().resolve("skytranslate").resolve("exports");
				Files.createDirectories(dir);
				String name = "cache-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".json";
				Path file = dir.resolve(name);
				int n = client.store().exportCacheJson(file);
				setFlash("Экспортировано записей: " + n + " • " + file.getFileName() + " (skytranslate/exports)");
			} catch (Exception e) {
				setFlash("Не удалось экспортировать кэш: " + e.getMessage());
			}
		});
		button("Импорт кэша", "Загрузить последний файл cache-*.json из skytranslate/exports. Ручные правки важнее автоматических переводов.", "Импорт", 0, 104, () -> {
			String msg;
			try {
				Path dir = client.gameDir().resolve("skytranslate").resolve("exports");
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
		button("Редактор кэша", "Поиск, просмотр и ручная правка сохранённых переводов; сброс к автоматическому переводу, удаление и повторный запрос нейросети.", "Открыть", 0, 104, () -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) mc.setScreenAndShow(new CacheEditorScreen(client));
		});
		button("Редактор Глоссария", "Просмотр базы терминов и пользовательских правок, добавление и удаление переопределений.", "Открыть", 0, 104, () -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) mc.setScreenAndShow(new GlossaryEditorScreen(client));
		});
		button("Обновить базу переводов", "Скачать свежую базу переводов из GitHub-репозитория и применить её. Ручные правки, кэш и глоссарий сохраняются. Ход обновления показывается внизу окна.", "Обновить", 0, 104, this::updateBaseNow);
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
		section("Обновление базы переводов");
		toggle("Автообновление базы переводов", "При запуске и раз в указанный интервал проверять GitHub-репозиторий и применять свежую базу переводов. Обновляется база переводов, а не сам мод.", () -> cfg.update.autoUpdate, v -> cfg.update.autoUpdate = v);
		slider("Интервал проверки", "Как часто проверять обновления базы переводов, в часах.", 1, 72, 1,
				() -> cfg.update.intervalHours, v -> cfg.update.intervalHours = (int) Math.round(v),
				v -> ((int) Math.round(v)) + " ч");
		text("Репозиторий базы", "Репозиторий GitHub с выпусками базы переводов (владелец/название).", 230, 100, "ukimaka/SkyTranslate-data",
				() -> cfg.update.repo, v -> cfg.update.repo = v == null ? "" : v.trim());

		section("Безопасность и отладка");
		toggle("Безопасный режим", "Разрешить запросы только к нейросети на этом же компьютере (localhost). Внешние адреса отключаются.", () -> cfg.safeMode, v -> cfg.safeMode = v);
		toggle("Отладка", "Подробные записи в журнал мода. Ключи API и текст чата в журнал не попадают.", () -> cfg.debug, v -> cfg.debug = v);
		button("Диагностический дамп", "Сохранить JSON-файл для описания ошибки: версии, настройки без ключей API, счётчики и последние непереведённые строки. Файл может содержать текст — проверьте его перед отправкой.", "Сделать", 0, 104, () -> {
			try {
				Path file = DebugDump.write(client);
				setFlash("Диагностический дамп: " + file);
			} catch (Exception e) {
				setFlash("Не удалось создать дамп: " + e.getMessage());
			}
		});

		section("Файлы");
		info("Конфиг", "Файл настроек: " + client.configManager().file());
		info("Кэш и экспорт", "Каталог: " + client.gameDir().resolve("skytranslate"));
	}

	// ---- Вкладка «О моде» ----

	private void buildAbout() {
		info("Версия", SkyTranslateMod.VERSION + " • Minecraft 26.3 • Fabric");
		info("Назначение", "Полная русская локализация Hypixel SkyBlock. Текст переводится только при отрисовке; оригинальные данные игры и сервера не изменяются.");
		info("Лицензия", "Код и база переводов — MIT. Английские ключи и часть данных основаны на NEU-REPO (MIT). Hypixel SkyBlock — товарный знак Hypixel Inc.; проект не связан с Hypixel.");

		section("Ссылки");
		button("GitHub (код)", "Исходный код мода и инструментов.", "Открыть", 0, 104, () -> openUrl("https://github.com/ukimaka/SkyTranslate"));
		button("GitHub (база)", "Переводы, глоссарий и выпуски базы.", "Открыть", 0, 104, () -> openUrl("https://github.com/ukimaka/SkyTranslate-data"));

		section("Благодарности");
		button("Hypixel SkyBlock Wiki", "Вики сообщества: справочные материалы и контекст для переводов.", "Открыть", 0, 104, () -> openUrl("https://hypixelskyblock.minecraft.wiki/"));
		info("NEU-REPO", "Английские названия и описания предметов (лицензия MIT).");
		info("Сообщество", "Проекты Skyblocker и SkyHanni — ориентир по интерфейсу и совместимости; Hypixel — за саму игру.");
		info("Дисклеймер", "Мод не содержит внутриигровых покупок, не собирает персональные данные и не отправляет ничего, кроме текста для перевода, выбранному провайдеру нейросети.");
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
		ns.searchOpen = searchOpen;
		ns.searchQuery = searchQuery;
		ns.expandedProvider = expandedProvider;
		ns.providersInitialized = providersInitialized;
		ns.expandedGroups.clear();
		ns.expandedGroups.addAll(expandedGroups);
		ns.providerFlash.putAll(providerFlash);
		ns.providerFlashUntil.putAll(providerFlashUntil);
		ns.flash = flash;
		ns.flashUntil = flashUntil;
		ns.baseUpdating = baseUpdating;
		mc.setScreenAndShow(ns);
	}

	private void selectCategory(int idx) {
		if (idx < 0 || idx >= CATEGORIES.length || idx == category) return;
		category = idx;
		scroll = 0;
		popup = null;
		keyCapture = -1;
		draggingSlider = null;
		draggingScrollbar = false;
		rebuildContent();
	}

	// ---- Поиск ----

	private void toggleSearch() {
		searchOpen = !searchOpen;
		if (searchBox != null) {
			positionSearchBox();
			if (searchOpen) {
				setFocused(searchBox);
				searchBox.moveCursorToEnd(false);
			} else {
				if (getFocused() == searchBox) setFocused(null);
				clearSearchQuery();
			}
		}
	}

	private void closeSearch() {
		searchOpen = false;
		if (searchBox != null) {
			positionSearchBox();
			if (getFocused() == searchBox) setFocused(null);
		}
		clearSearchQuery();
	}

	private void clearSearchQuery() {
		boolean had = searchQuery != null && !searchQuery.isEmpty();
		searchQuery = "";
		if (had) {
			if (searchBox != null) {
				suppressSearchRebuild = true;
				searchBox.setValue("");
				suppressSearchRebuild = false;
			}
			rebuildContent();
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
		items.add(new PopupItem("Убрать", true, false, () -> clearKey(c.keyType)));
		items.add(new PopupItem("Сбросить", false, false, () -> resetKey(c.keyType)));
		openPopup(items, c.ctrlX, c.ctrlY + 24, Math.max(112, c.ctrlW));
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
		openPopup(items, c.ctrlX, c.ctrlY + 24, Math.max(150, c.ctrlW));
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
			int base = wellY + 12;
			for (int pass = 0; pass < 3; pass++) {
				int y = base - scroll;
				int sum = 0;
				for (Card c : cards) {
					c.x = cardX;
					c.w = cardW;
					if (c.kind == K_SECTION) {
						c.y = y;
						c.h = SECTION_H;
						y += c.h;
						sum += c.h;
					} else if (c.kind == K_GROUP) {
						layoutGroup(c, y);
						y += c.h + CARD_GAP;
						sum += c.h + CARD_GAP;
					} else if (c.kind == K_PROVIDER) {
						layoutProvider(c, y);
						y += c.h + CARD_GAP;
						sum += c.h + CARD_GAP;
					} else {
						layoutSimple(c, y);
						y += c.h + CARD_GAP;
						sum += c.h + CARD_GAP;
					}
				}
				totalH = sum + 12;
				int max = Math.max(0, totalH - wellH);
				if (scroll > max) {
					scroll = max;
					continue;
				}
				if (scroll < 0) scroll = 0;
				break;
			}
		}
		for (StyledEditBox b : contentFields) {
			boolean vis = b.outerX() >= wellX && b.outerX() + b.outerW() <= wellX + wellW
					&& b.outerY() >= wellY && b.outerY() + b.outerH() <= wellY + wellH;
			b.visible = vis;
			if (!vis && getFocused() == b) setFocused(null);
		}
	}

	private void layoutSimple(Card c, int y) {
		c.x = cardX;
		c.w = cardW;
		c.y = y;
		int pad = CARD_PAD;
		int bodyTop = y + CARD_BODY_TOP;
		int controlW;
		int controlH;
		switch (c.kind) {
			case K_TOGGLE -> {
				controlW = UiDraw.TOGGLE_W;
				controlH = UiDraw.TOGGLE_H;
			}
			case K_SLIDER -> {
				controlW = 206;
				controlH = UiDraw.SLIDER_H;
			}
			case K_KEY -> {
				controlW = 128;
				controlH = 20;
			}
			case K_BUTTON -> {
				controlW = Math.max(80, Math.min(c.fixedW <= 0 ? 100 : c.fixedW, c.w - pad * 2));
				controlH = 20;
			}
			case K_CHOICE -> {
				controlW = Math.max(100, Math.min(c.fixedW <= 0 ? 140 : c.fixedW, c.w - pad * 2));
				controlH = 20;
			}
			case K_TEXT -> {
				controlW = Math.max(100, Math.min(c.fixedW <= 0 ? 220 : c.fixedW, c.w - pad * 2));
				controlH = 20;
			}
			default -> {
				controlW = 0;
				controlH = 0;
			}
		}
		c.ctrlW = controlW;
		c.ctrlH = controlH;

		if (c.kind == K_INFO) {
			c.descLines = wrapText(c.desc, c.w - pad * 2);
			c.descX = c.x + pad;
			c.descY = bodyTop;
			int lines = Math.max(1, c.descLines.size());
			c.h = CARD_BODY_TOP + lines * 10 + CARD_BOTTOM;
			return;
		}

		int fullW = c.w - pad * 2;
		boolean hasDesc = c.desc != null && !c.desc.isEmpty();
		int sideW = fullW - controlW - 14;
		boolean side = hasDesc && sideW >= 160;
		List<String> lines = hasDesc ? wrapText(c.desc, side ? sideW : fullW) : List.of();
		int linesH = lines.size() * 10;
		int bodyH;
		if (side) {
			bodyH = Math.max(controlH, linesH);
			c.ctrlX = c.x + pad;
			c.ctrlY = bodyTop + (bodyH - controlH) / 2;
			c.descX = c.x + pad + controlW + 14;
			c.descY = bodyTop + (bodyH - linesH) / 2;
		} else {
			bodyH = controlH + (lines.isEmpty() ? 0 : 6 + linesH);
			c.ctrlX = c.x + pad;
			c.ctrlY = bodyTop;
			c.descX = c.x + pad;
			c.descY = bodyTop + controlH + 6;
		}
		c.descLines = lines;
		c.h = CARD_BODY_TOP + bodyH + CARD_BOTTOM;

		if (c.kind == K_TEXT && c.box != null) {
			placeField(c.box, c.ctrlX, c.ctrlY, c.ctrlW, 20);
		}
	}

	private void layoutGroup(Card c, int y) {
		c.x = cardX;
		c.w = cardW;
		c.y = y;
		c.childLayouts.clear();
		if (!c.expanded) {
			c.h = 28;
			return;
		}
		int cy = y + 30;
		int textW = Math.max(80, c.w - 100);
		for (TreeChild ch : c.children) {
			List<String> lines = wrapText(ch.desc, textW);
			int rowH = 8 + 10 + (lines.isEmpty() ? 0 : 2 + lines.size() * 10) + 8;
			ChildLayout l = new ChildLayout();
			l.y = cy;
			l.h = rowH;
			l.toggleX = c.x + 20;
			l.toggleY = cy + 6;
			l.labelX = c.x + 80;
			l.labelY = cy + 8;
			l.descX = c.x + 80;
			l.descY = cy + 20;
			l.descLines = lines;
			c.childLayouts.add(l);
			cy += rowH;
		}
		c.h = (cy - y) + 6;
	}

	private void layoutProvider(Card c, int y) {
		c.x = cardX;
		c.w = cardW;
		c.y = y;
		c.buttons.clear();
		if (!c.providerExpanded) {
			c.h = 28;
			return;
		}
		int padX = 20;
		int fieldX = c.x + 108;
		int fieldW = Math.max(80, c.w - 108 - padX);
		int bodyTop = y + 34;
		StyledEditBox[] boxes = {c.provUrl, c.provModel, c.provKey};
		for (int i = 0; i < boxes.length; i++) {
			StyledEditBox b = boxes[i];
			if (b != null) placeField(b, fieldX, bodyTop + i * 26 + 3, fieldW, 20);
		}
		int buttonsTop = bodyTop + 3 * 26 + 6;
		String id = c.providerId;
		boolean isActive = id != null && id.equals(activeProviderId());
		c.buttons.add(new Btn("Проверить подключение", 1, () -> startProviderCheck(id)));
		c.buttons.add(new Btn("Очистить ключ", 3, () -> confirm("Очистить ключ API", "Удалить сохранённый ключ API для «" + providerShortTitle(id) + "»? Ключ можно ввести заново.", () -> {
			Config.ProviderPreset q = cfg.preset(id);
			if (q != null) q.apiKey = "";
			providerFlash.remove(id);
			providerFlashUntil.remove(id);
			save();
			setFlash("Ключ API очищен.");
		}, null)));
		if (isActive) c.buttons.add(new Btn("Выбран", 2, () -> { }));
		else c.buttons.add(new Btn("Использовать", 2, () -> setActiveProvider(id)));

		int x0 = c.x + padX;
		int maxRight = c.x + c.w - padX;
		int gap = 8;
		int cx = x0;
		int rowY = buttonsTop;
		for (Btn b : c.buttons) {
			b.w = Math.max(76, font.width(b.label) + 28);
			b.h = 20;
			if (cx > x0 && cx + b.w > maxRight) {
				cx = x0;
				rowY += 24;
			}
			b.x = cx;
			b.y = rowY;
			cx += b.w + gap;
		}
		int btnBottom = rowY + 20;
		int statusY = btnBottom + 9;
		c.statusY = statusY;
		// Под статус зарезервированы две строки: сводка активного провайдера бывает длинной.
		c.h = (statusY + 20 + 10) - y;
	}

	private void updateSliderFromMouse(Card c, double mx) {
		if (c == null || c.setNum == null) return;
		double t = (mx - (c.ctrlX + 4)) / Math.max(1, UiDraw.SLIDER_TRACK_W - 8);
		t = Math.max(0.0, Math.min(1.0, t));
		double v = c.min + t * (c.max - c.min);
		if (c.step > 0) v = Math.round(v / c.step) * c.step;
		v = Math.max(c.min, Math.min(c.max, v));
		c.setNum.accept(v);
	}

	// ---- Прокрутка ----

	private int maxScroll() {
		return Math.max(0, totalH - wellH);
	}

	private void setScroll(int value) {
		int nv = Math.max(0, Math.min(maxScroll(), value));
		if (nv != scroll) {
			scroll = nv;
			layoutContent();
		}
	}

	private int scrollThumbH() {
		int trackH = Math.max(1, wellH - 12);
		return Math.max(24, Math.min(trackH, (int) Math.round(trackH * (wellH / (double) Math.max(1, totalH)))));
	}

	private int scrollThumbY() {
		int trackY = wellY + 6;
		int trackH = Math.max(1, wellH - 12);
		int thumbH = scrollThumbH();
		int max = maxScroll();
		double t = max <= 0 ? 0 : Math.max(0, Math.min(1, scroll / (double) max));
		return trackY + (int) Math.round((trackH - thumbH) * t);
	}

	// ---- Отрисовка ----

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.fill(0, 0, width, height, Theme.BG_DIM);
		g.fillGradient(0, 0, width, height, 0x90101218, 0xC0080A0E);
	}

	private void drawBorder(GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
		g.fill(x, y, x + w, y + 1, color);
		g.fill(x, y + h - 1, x + w, y + h, color);
		g.fill(x, y, x + 1, y + h, color);
		g.fill(x + w - 1, y, x + w, y + h, color);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		boolean interactive = popup == null && keyCapture < 0;

		// Тень окна и само окно
		g.fill(panelX + 2, panelY + 3, panelX + panelW + 2, panelY + panelH + 3, 0x90000000);
		g.fill(panelX, panelY, panelX + panelW, panelY + panelH, Theme.PANEL);
		drawBorder(g, panelX, panelY, panelW, panelH, Theme.BORDER);

		// Внутренняя рамка
		g.fill(innerX, innerY, innerX + innerW, innerY + innerH, Theme.PANEL);
		drawBorder(g, innerX, innerY, innerW, innerH, Theme.BORDER);

		// Верхняя плашка: версия + название по центру, иконки справа
		String head = SkyTranslateMod.VERSION + " SkyTranslate";
		int hw = font.width(head);
		g.text(font, head, innerX + (innerW - hw) / 2, innerY + 7, 0xFFD8D8E0, false);
		UiDraw.greenBadge(g, innerX + innerW - 46, innerY + 5);
		UiDraw.pin(g, innerX + innerW - 24, innerY + 6, 0xFFE8EAF0);
		g.fill(innerX + 1, innerY + HEADER_H, innerX + innerW - 1, innerY + HEADER_H + 1, 0xFF101016);

		// Левая панель категорий
		drawSidebar(g, mouseX, mouseY, interactive);

		// Лупа над карточками
		boolean magHover = interactive && inRect(mouseX, mouseY, magX - 2, magY - 2, 20, 20);
		UiDraw.magnifier(g, magX, magY, magHover, searchOpen);

		// Врезная панель содержимого: тот же графит, что у окна, тонкая рамка и тень,
		// карточки приподняты над ней за счёт многослойной тёмной рамки-тени.
		g.fill(wellX - 1, wellY, wellX, wellY + wellH + 1, 0xFF101016);
		g.fill(wellX, wellY + wellH, wellX + wellW + 1, wellY + wellH + 1, 0xFF101016);
		g.fill(wellX, wellY, wellX + wellW, wellY + wellH, Theme.PANEL);
		drawBorder(g, wellX, wellY, wellW, wellH, Theme.BORDER);
		// Полоса прокрутки: тёмная вертикальная дорожка справа внутри панели.
		g.fill(wellX + wellW - 15, wellY + 1, wellX + wellW - 1, wellY + wellH - 1, 0xFF17171D);

		// Карточки (обрезаются по области прокрутки)
		g.enableScissor(wellX, wellY, wellX + wellW, wellY + wellH);
		for (Card c : cards) drawCard(g, c, mouseX, mouseY, interactive);
		g.disableScissor();

		// Полоса прокрутки
		drawScrollbar(g, mouseX, mouseY, interactive);

		// Футер
		drawFooter(g, mouseX, mouseY, interactive);

		// Поля ввода (EditBox) поверх карточек
		super.extractRenderState(g, mouseX, mouseY, delta);

		// Всплывающее меню — поверх всего
		drawPopup(g, mouseX, mouseY);
	}

	private void drawSidebar(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean interactive) {
		g.fill(sidebarX - 2, sidebarY, sidebarX, sidebarY + sidebarH + 2, 0xFF08080E);
		g.fill(sidebarX, sidebarY + sidebarH, sidebarX + sidebarW + 2, sidebarY + sidebarH + 2, 0xFF08080E);
		g.fill(sidebarX, sidebarY, sidebarX + sidebarW, sidebarY + sidebarH, Theme.SIDEBAR);
		drawBorder(g, sidebarX, sidebarY, sidebarW, sidebarH, Theme.SIDEBAR_BORDER);
		String cap = "Категории";
		int cw = font.width(cap);
		g.text(font, cap, sidebarX + (sidebarW - cw) / 2, sidebarY + 12, Theme.ACCENT, false);
		int tabH = tabHeight();
		for (int i = 0; i < CATEGORIES.length; i++) {
			int ty = sidebarY + 34 + i * tabH;
			boolean active = i == category;
			String label = CATEGORIES[i];
			int lw = font.width(label);
			int tx = sidebarX + (sidebarW - lw) / 2;
			int textY = ty + (tabH - 8) / 2;
			boolean hover = interactive && inRect(mouseX, mouseY, sidebarX, ty, sidebarW, tabH);
			if (active) {
				g.text(font, label, tx, textY, Theme.CYAN, false);
				int uy = textY + 10;
				if (uy < ty + tabH) g.fill(tx, uy, tx + lw, uy + 1, Theme.CYAN);
			} else {
				if (hover) g.fill(sidebarX + 10, ty + 1, sidebarX + sidebarW - 10, ty + tabH - 1, 0xFF1E1E27);
				g.text(font, label, tx, textY, hover ? 0xFFFFFFFF : 0xFFB9BCC7, false);
			}
		}
	}

	private void drawScrollbar(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean interactive) {
		if (totalH <= wellH || wellH <= 0) return;
		int trackX = wellX + wellW - 10;
		int trackY = wellY + 6;
		int trackH = Math.max(1, wellH - 12);
		int thumbH = scrollThumbH();
		int thumbY = scrollThumbY();
		g.fill(trackX, trackY, trackX + 4, trackY + trackH, 0xFF0E0E13);
		boolean hover = interactive && inRect(mouseX, mouseY, trackX - 4, trackY, 12, trackH);
		int col = draggingScrollbar ? Theme.CYAN : (hover ? 0xFF5A5A6E : 0xFF3C3C48);
		g.fill(trackX, thumbY, trackX + 4, thumbY + thumbH, col);
	}

	private void drawFooter(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean interactive) {
		g.fill(innerX + 1, footerTop, innerX + innerW - 1, footerTop + 1, 0xFF101016);
		g.text(font, "Автосохранение", innerX + 12, footerTop + 9, Theme.TEXT_MUTED, false);
		int fx = innerX + 12 + font.width("Автосохранение") + 16;
		int maxFlash = Math.max(40, doneX - 12 - fx);
		if (keyCapture >= 0) {
			g.text(font, UiDraw.trim(font, "Нажмите нужную клавишу. Esc — отмена", maxFlash), fx, footerTop + 9, Theme.CYAN, false);
		} else if (!flash.isBlank() && System.currentTimeMillis() < flashUntil) {
			g.text(font, UiDraw.trim(font, flash, maxFlash), fx, footerTop + 9, flashColor(flash), false);
		}
		boolean hover = interactive && inRect(mouseX, mouseY, doneX, doneY, DONE_W, DONE_H);
		UiDraw.button(g, font, doneX, doneY, DONE_W, DONE_H, "Готово", 2, hover);
	}

	private void drawCard(GuiGraphicsExtractor g, Card c, int mouseX, int mouseY, boolean interactive) {
		if (c.y >= wellY + wellH || c.y + c.h <= wellY) return;
		if (c.kind == K_SECTION) {
			String t = c.title;
			int tw = font.width(t);
			int tx = c.x + (c.w - tw) / 2;
			int ty = c.y + 8;
			g.text(font, t, tx, ty, Theme.SECTION_TEXT, false);
			int lineY = ty + 3;
			g.fill(tx - 18, lineY, tx - 8, lineY + 1, Theme.SECTION_LINE);
			g.fill(tx + tw + 8, lineY, tx + tw + 18, lineY + 1, Theme.SECTION_LINE);
			return;
		}
		boolean inWell = interactive && inRect(mouseX, mouseY, wellX, wellY, wellW, wellH);
		boolean activeProv = c.kind == K_PROVIDER && c.providerId != null && c.providerId.equals(activeProviderId());
		int border = activeProv ? Theme.ACTIVE_PROVIDER_BORDER : Theme.CARD_BORDER;

		// Многослойная тень-рамка как в Skyblocker: чёрный контур, тёмно-серый пояс, внутренняя тень.
		g.fill(c.x - 4, c.y - 4, c.x + c.w + 5, c.y + c.h + 5, 0xFF08080E);
		g.fill(c.x - 3, c.y - 3, c.x + c.w + 4, c.y + c.h + 4, 0xFF17171D);
		g.fill(c.x - 1, c.y - 1, c.x + c.w + 2, c.y + c.h + 2, 0xFF0B0B10);
		g.fill(c.x, c.y, c.x + c.w, c.y + c.h, Theme.CARD);
		drawBorder(g, c.x, c.y, c.w, c.h, border);

		if (c.kind == K_GROUP) {
			drawGroup(g, c, mouseX, mouseY, inWell);
			return;
		}
		if (c.kind == K_PROVIDER) {
			drawProvider(g, c, mouseX, mouseY, inWell);
			return;
		}

		// Заголовок карточки по центру и тонкая внутренняя линия
		String t = UiDraw.trim(font, c.title, c.w - 32);
		int tw = font.width(t);
		g.text(font, t, c.x + (c.w - tw) / 2, c.y + 6, Theme.TITLE_TEXT, false);
		g.fill(c.x + 14, c.y + 18, c.x + c.w - 14, c.y + 19, Theme.CARD_DIVIDER);

		if (c.kind == K_INFO) {
			drawLines(g, c.descLines, c.descX, c.descY, Theme.DESC_TEXT);
			return;
		}

		boolean hover = inWell && inRect(mouseX, mouseY, c.ctrlX - 3, c.ctrlY - 3, c.ctrlW + 6, c.ctrlH + 6);
		switch (c.kind) {
			case K_TOGGLE -> UiDraw.toggle(g, c.ctrlX, c.ctrlY, c.getBool != null && c.getBool.getAsBoolean(), hover);
			case K_SLIDER -> {
				boolean dragging = draggingSlider == c;
				boolean slHover = inWell && inRect(mouseX, mouseY, c.ctrlX - 4, c.ctrlY - 2, UiDraw.SLIDER_TRACK_W + 8, 20);
				double v = c.getNum == null ? c.min : c.getNum.getAsDouble();
				double tt = (v - c.min) / Math.max(1e-9, c.max - c.min);
				UiDraw.sliderTrack(g, c.ctrlX, c.ctrlY, UiDraw.SLIDER_TRACK_W, tt, slHover, dragging);
				String val = c.fmt == null ? "" : c.fmt.apply(v);
				g.text(font, UiDraw.trim(font, val, 86), c.ctrlX + 120, c.ctrlY + 4, (slHover || dragging) ? 0xFFFFFFFF : 0xFFE0E0E6, false);
			}
			case K_BUTTON -> UiDraw.button(g, font, c.ctrlX, c.ctrlY, c.ctrlW, 20, c.buttonLabel, c.buttonStyle, hover);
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
				UiDraw.buttonBg(g, c.ctrlX, c.ctrlY, c.ctrlW, 20, 0, hover);
				g.text(font, UiDraw.trim(font, lab, c.ctrlW - 28), c.ctrlX + 9, c.ctrlY + 6, 0xFFE8E8EE, false);
				UiDraw.chevronDown(g, c.ctrlX + c.ctrlW - 14, c.ctrlY + 9, hover ? 0xFFFFFFFF : 0xFFA8A8B8);
			}
			case K_KEY -> {
				boolean capturing = keyCapture == c.keyType;
				int code = capturing ? 0 : keyCodeFor(c.keyType);
				String name = capturing ? "Нажмите клавишу…" : keyDisplay(c.keyType, code);
				boolean unset = !capturing && keyUnset(c.keyType, code);
				UiDraw.buttonBg(g, c.ctrlX, c.ctrlY, c.ctrlW, 20, capturing ? 1 : 0, hover && !capturing);
				int tc = capturing ? 0xFFEAFFFF : (unset ? 0xFF9A9AA8 : 0xFFE8E8EE);
				int nw = font.width(name);
				g.text(font, name, c.ctrlX + (c.ctrlW - nw) / 2, c.ctrlY + 6, tc, false);
			}
			default -> { }
		}
		drawLines(g, c.descLines, c.descX, c.descY, Theme.DESC_TEXT);
	}

	private void drawLines(GuiGraphicsExtractor g, List<String> lines, int x, int y, int color) {
		if (lines == null) return;
		int yy = y;
		for (String line : lines) {
			if (line != null && !line.isEmpty()) g.text(font, line, x, yy, color, false);
			yy += 10;
		}
	}

	private void drawGroup(GuiGraphicsExtractor g, Card c, int mouseX, int mouseY, boolean inWell) {
		boolean headerHover = inWell && inRect(mouseX, mouseY, c.x, c.y, c.w, 28);
		if (headerHover) g.fill(c.x + 1, c.y + 1, c.x + c.w - 1, c.y + 27, 0xFF25252F);
		UiDraw.chevron(g, c.x + 15, c.y + 11, c.expanded, c.expanded ? Theme.CYAN : 0xFFB8B8C6);
		String t = c.title;
		int tw = font.width(t);
		g.text(font, t, c.x + (c.w - tw) / 2, c.y + 10, c.expanded ? 0xFFF2F2F6 : 0xFFE2E2E8, false);
		int enabled = 0;
		for (TreeChild ch : c.children) if (ch.get != null && ch.get.getAsBoolean()) enabled++;
		String cnt = enabled + " / " + c.children.size();
		g.text(font, cnt, c.x + c.w - 20 - font.width(cnt), c.y + 10, 0xFF83838F, false);
		if (!c.expanded) return;
		g.fill(c.x + 14, c.y + 28, c.x + c.w - 14, c.y + 29, Theme.CARD_DIVIDER);
		for (int i = 0; i < c.childLayouts.size() && i < c.children.size(); i++) {
			ChildLayout l = c.childLayouts.get(i);
			TreeChild ch = c.children.get(i);
			boolean rowHover = inWell && inRect(mouseX, mouseY, c.x + 8, l.y, c.w - 16, l.h);
			if (rowHover) g.fill(c.x + 8, l.y, c.x + c.w - 8, l.y + l.h, 0xFF262630);
			boolean tHover = inWell && inRect(mouseX, mouseY, l.toggleX - 4, l.toggleY - 4, 56, 24);
			UiDraw.toggle(g, l.toggleX, l.toggleY, ch.get != null && ch.get.getAsBoolean(), tHover);
			g.text(font, ch.label, l.labelX, l.labelY, rowHover ? 0xFFFFFFFF : 0xFFE4E4EA, false);
			drawLines(g, l.descLines, l.descX, l.descY, Theme.DESC_TEXT);
			if (i < c.childLayouts.size() - 1) g.fill(c.x + 20, l.y + l.h - 1, c.x + c.w - 20, l.y + l.h, 0xFF2B2B35);
		}
	}

	private void drawProvider(GuiGraphicsExtractor g, Card c, int mouseX, int mouseY, boolean inWell) {
		boolean active = c.providerId != null && c.providerId.equals(activeProviderId());
		boolean headerHover = inWell && inRect(mouseX, mouseY, c.x, c.y, c.w, 28);
		if (headerHover) g.fill(c.x + 1, c.y + 1, c.x + c.w - 1, c.y + 27, 0xFF25252F);
		UiDraw.chevron(g, c.x + 15, c.y + 11, c.providerExpanded, c.providerExpanded ? Theme.CYAN : 0xFFB8B8C6);
		String t = UiDraw.trim(font, c.title, c.w - 118);
		int tw = font.width(t);
		g.text(font, t, c.x + (c.w - tw) / 2, c.y + 10, active ? Theme.ACTIVE_PROVIDER_TEXT : 0xFFE8E8EE, false);
		if (active) {
			String tag = "Активен";
			g.text(font, tag, c.x + c.w - 20 - font.width(tag), c.y + 10, Theme.CYAN, false);
		}
		if (!c.providerExpanded) return;
		g.fill(c.x + 14, c.y + 28, c.x + c.w - 14, c.y + 29, Theme.CARD_DIVIDER);
		int bodyTop = c.y + 34;
		String[] labels = {"Адрес API", "Модель", "Ключ API"};
		for (int i = 0; i < 3; i++) {
			g.text(font, labels[i], c.x + 20, bodyTop + i * 26 + 9, 0xFFC9CAD3, false);
		}
		for (Btn b : c.buttons) {
			boolean hov = inWell && inRect(mouseX, mouseY, b.x, b.y, b.w, b.h);
			UiDraw.button(g, font, b.x, b.y, b.w, b.h, b.label, b.style, hov);
		}
		String st = c.statusText == null || c.statusText.isBlank() ? "Ключ не задан" : c.statusText;
		List<String> sl = wrapText("Статус: " + st, c.w - 40);
		if (sl.size() > 2) {
			sl = new ArrayList<>(sl.subList(0, 2));
			sl.set(1, UiDraw.trim(font, sl.get(1) + "…", c.w - 40));
		}
		drawLines(g, sl, c.x + 20, c.statusY, statusColor(st));
	}

	private void drawPopup(GuiGraphicsExtractor g, int mouseX, int mouseY) {
		if (popup == null) return;
		int h = popup.items.size() * 18 + 6;
		g.fill(popup.x + 2, popup.y + 2, popup.x + popup.w + 2, popup.y + h + 2, 0xA0000000);
		g.fill(popup.x, popup.y, popup.x + popup.w, popup.y + h, Theme.POPUP_BG);
		drawBorder(g, popup.x, popup.y, popup.w, h, Theme.POPUP_BORDER);
		for (int i = 0; i < popup.items.size(); i++) {
			PopupItem it = popup.items.get(i);
			int iy = popup.y + 3 + i * 18;
			boolean hover = inRect(mouseX, mouseY, popup.x, iy, popup.w, 18);
			if (hover) {
				g.fill(popup.x + 1, iy, popup.x + popup.w - 1, iy + 18, Theme.POPUP_HOVER);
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

		// Клик по видимому полю ввода — отдаём EditBox (фокус, курсор, выделение).
		if (searchOpen && searchBox != null && searchBox.visible && searchBox.contains(mx, my)) {
			return super.mouseClicked(event, doubled);
		}
		for (StyledEditBox b : contentFields) {
			if (b.visible && b.contains(mx, my)) {
				return super.mouseClicked(event, doubled);
			}
		}
		if (getFocused() != null) setFocused(null);
		if (button != 1) return true;

		// Лупа
		if (inRect(mx, my, magX - 2, magY - 2, 20, 20)) {
			toggleSearch();
			return true;
		}

		// Вкладки слева
		if (inRect(mx, my, sidebarX, sidebarY, sidebarW, sidebarH)) {
			int tabH = tabHeight();
			int startY = sidebarY + 34;
			if (my >= startY) {
				int idx = (int) Math.floor((my - startY) / Math.max(1, tabH));
				if (idx >= 0 && idx < CATEGORIES.length) {
					selectCategory(idx);
					return true;
				}
			}
			return true;
		}

		// «Готово»
		if (inRect(mx, my, doneX, doneY, DONE_W, DONE_H)) {
			closeScreen();
			return true;
		}

		// Полоса прокрутки
		if (totalH > wellH && inRect(mx, my, wellX + wellW - 18, wellY, 18, wellH)) {
			int trackY = wellY + 6;
			int trackH = Math.max(1, wellH - 12);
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
		if (c.kind == K_GROUP) {
			if (inRect(mx, my, c.x, c.y, c.w, 28)) {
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
			if (inRect(mx, my, c.x, c.y, c.w, 28)) {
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
			if (inRect(mx, my, c.ctrlX - 4, c.ctrlY - 3, UiDraw.SLIDER_TRACK_W + 8, c.ctrlH + 6)) {
				draggingSlider = c;
				updateSliderFromMouse(c, mx);
				save();
				return true;
			}
			return false;
		}
		if (c.kind == K_BUTTON) {
			if (inRect(mx, my, c.ctrlX, c.ctrlY, c.ctrlW, 20)) {
				if (c.action != null) c.action.run();
				return true;
			}
			return false;
		}
		if (c.kind == K_CHOICE) {
			if (inRect(mx, my, c.ctrlX, c.ctrlY, c.ctrlW, 20)) {
				openChoiceMenu(c);
				return true;
			}
			return false;
		}
		if (c.kind == K_KEY) {
			if (inRect(mx, my, c.ctrlX, c.ctrlY, c.ctrlW, 20)) {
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
			int trackY = wellY + 6;
			int trackH = Math.max(1, wellH - 12);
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
			int step = (int) Math.round(scrollY * 36);
			if (step != 0) setScroll(scroll - step);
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
		if (key == InputConstants.KEY_ESCAPE && searchOpen) {
			closeSearch();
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
