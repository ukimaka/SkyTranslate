package ru.skytranslate.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.data.GlossaryTerm;
import ru.skytranslate.core.data.ItemEntry;
import ru.skytranslate.core.service.TranslationService;
import ru.skytranslate.core.validate.BaseValidator;
import ru.skytranslate.mc.ui.ActionButton;
import ru.skytranslate.mc.ui.ChoiceWidget;
import ru.skytranslate.mc.ui.ConfirmDialog;
import ru.skytranslate.mc.ui.SidebarTab;
import ru.skytranslate.mc.ui.SliderWidget;
import ru.skytranslate.mc.ui.Theme;
import ru.skytranslate.mc.ui.ToggleWidget;

import java.awt.Desktop;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * Экран настроек в духе Skyblocker: тёмное окно, категории слева, опции и описания справа.
 * Свой UI без YACL/Dandelion/MoulConfig; всё на русском.
 */
public final class ConfigScreen extends Screen {
	private static final String[] CATEGORIES = {
			"Основное", "Группы перевода", "Чат", "LLM-агент", "Кэш", "Глоссарий", "Переводчику", "Дополнительно", "О моде"
	};

	private static final int TITLE_H = 26;
	private static final int FOOTER_H = 26;
	private static final int SIDEBAR_W = 148;
	private static final int ROW_H_MIN = 26;
	private static final int SCROLLBAR_W = 6;

	private final SkyTranslateClient client;
	private final Config cfg;
	private int category;
	private int scroll;
	private int totalHeight;
	private int panelX, panelY, panelW, panelH;
	private int sidebarX, sidebarY, sidebarW;
	private int contentX, contentY, contentW, contentH;
	private String flash = "";
	private long flashUntil = 0;
	private final List<Row> rows = new ArrayList<>();
	private final List<SidebarTab> tabs = new ArrayList<>();

	private static final class Row {
		String label = "";
		String desc = "";
		int height = ROW_H_MIN;
		int controlW = 0;
		boolean section;
		boolean info;
		AbstractWidgetHolder holder;
		int y;
	}

	private interface AbstractWidgetHolder { }

	private static final class WidgetHolder implements AbstractWidgetHolder {
		final net.minecraft.client.gui.components.AbstractWidget widget;
		WidgetHolder(net.minecraft.client.gui.components.AbstractWidget w) { this.widget = w; }
	}

	public ConfigScreen(SkyTranslateClient client) { this(client, 0); }

	public ConfigScreen(SkyTranslateClient client, int initialCategory) {
		super(Component.literal("SkyTranslate"));
		this.client = client;
		this.cfg = client.config();
		this.category = Math.max(0, Math.min(CATEGORIES.length - 1, initialCategory));
	}

	@Override
	protected void init() {
		computeLayout();
		rebuildAll();
	}

	private void computeLayout() {
		panelW = Math.min(width - 16, 760);
		panelH = Math.min(height - 16, 430);
		panelX = (width - panelW) / 2;
		panelY = (height - panelH) / 2;
		sidebarX = panelX + 8;
		sidebarY = panelY + TITLE_H + 10;
		sidebarW = SIDEBAR_W;
		contentX = panelX + SIDEBAR_W + 12;
		contentY = panelY + TITLE_H + 8;
		contentW = panelX + panelW - 10 - SCROLLBAR_W - 2 - contentX;
		contentH = panelY + panelH - FOOTER_H - 6 - contentY;
	}

	private void rebuildAll() {
		clearWidgets();
		tabs.clear();
		rows.clear();
		scroll = 0;
		for (int i = 0; i < CATEGORIES.length; i++) {
			final int idx = i;
			SidebarTab tab = new SidebarTab(sidebarX, sidebarY + i * 22, sidebarW, CATEGORIES[i],
					() -> category == idx,
					() -> {
						Minecraft mc = Minecraft.getInstance();
						if (mc != null) mc.execute(() -> { if (mc.gui.screen() == this) selectCategory(idx); });
					});
			tabs.add(tab);
			addRenderableWidget(tab);
		}
		addRenderableWidget(new ActionButton(panelX + panelW - 94, panelY + panelH - FOOTER_H + 4, 82, 18, "Готово",
				() -> { save(); Minecraft mc = Minecraft.getInstance(); if (mc != null) mc.setScreenAndShow(null); },
				0xFF2E7D32, 0xFFFFFFFF));
		buildRows();
		for (Row r : rows) {
			if (r.holder instanceof WidgetHolder wh) addRenderableWidget(wh.widget);
		}
		layoutRows();
	}

	private void selectCategory(int idx) {
		if (idx < 0 || idx >= CATEGORIES.length || idx == category) return;
		category = idx;
		rebuildAll();
	}

	private void save() {
		if (client != null && client.configManager() != null) client.configManager().save();
	}

	private void reopen() {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) mc.setScreenAndShow(new ConfigScreen(client, category));
	}

	private void confirm(String message, Runnable onYes, Runnable onNo) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) return;
		mc.setScreenAndShow(new ConfirmDialog(client, message,
				() -> { if (onYes != null) onYes.run(); save(); reopen(); },
				() -> { if (onNo != null) onNo.run(); save(); reopen(); }));
	}

	/** Показать сообщение в футере (в т.ч. на только что открытом экране). */
	public void flashMessage(String message) {
		setFlash(message);
	}

	private void setFlash(String message) {
		this.flash = message == null ? "" : message;
		this.flashUntil = System.currentTimeMillis() + 10_000L;
	}

	private Row section(String label) {
		Row r = new Row();
		r.section = true;
		r.label = label;
		r.height = 24;
		rows.add(r);
		return r;
	}

	private Row info(String label, String desc) {
		Row r = new Row();
		r.info = true;
		r.label = label;
		r.desc = desc == null ? "" : desc;
		r.height = calcHeight(r.desc, contentW - 24, false);
		rows.add(r);
		return r;
	}

	private Row toggle(String label, String desc, BooleanSupplier getter, Consumer<Boolean> setter) {
		Row r = new Row();
		r.label = label;
		r.desc = desc == null ? "" : desc;
		r.controlW = 34;
		r.height = calcHeight(r.desc, contentW - r.controlW - 34, true);
		ToggleWidget w = new ToggleWidget(0, 0, getter, setter);
		r.holder = new WidgetHolder(w);
		rows.add(r);
		return r;
	}

	private Row toggleConfirm(String label, String desc, BooleanSupplier getter, Consumer<Boolean> setter, String confirmMessage) {
		return toggle(label, desc, getter, v -> {
			boolean old = getter.getAsBoolean();
			if (v && !old) {
				confirm(confirmMessage, () -> setter.accept(true), () -> setter.accept(false));
			} else {
				setter.accept(v);
				save();
			}
		});
	}

	private Row choice(String label, String desc, int controlW, String[] labels, String[] values, Supplier<String> getter, Consumer<String> setter) {
		Row r = new Row();
		r.label = label;
		r.desc = desc == null ? "" : desc;
		r.controlW = controlW;
		r.height = calcHeight(r.desc, contentW - controlW - 34, true);
		ChoiceWidget w = new ChoiceWidget(0, 0, controlW, labels, values, getter, v -> { setter.accept(v); save(); });
		r.holder = new WidgetHolder(w);
		rows.add(r);
		return r;
	}

	private Row choiceConfirm(String label, String desc, int controlW, String[] labels, String[] values,
			Supplier<String> getter, Consumer<String> setter, String confirmValue, String confirmMessage) {
		Row r = new Row();
		r.label = label;
		r.desc = desc == null ? "" : desc;
		r.controlW = controlW;
		r.height = calcHeight(r.desc, contentW - controlW - 34, true);
		ChoiceWidget w = new ChoiceWidget(0, 0, controlW, labels, values, getter, v -> {
			if (confirmValue != null && confirmValue.equalsIgnoreCase(v)) {
				confirm(confirmMessage, () -> setter.accept(v), () -> { });
			} else {
				setter.accept(v);
				save();
			}
		});
		r.holder = new WidgetHolder(w);
		rows.add(r);
		return r;
	}

	private Row slider(String label, String desc, int controlW, double min, double max, double step,
			DoubleSupplier getter, DoubleConsumer setter, DoubleFunction<String> format) {
		Row r = new Row();
		r.label = label;
		r.desc = desc == null ? "" : desc;
		r.controlW = controlW;
		r.height = calcHeight(r.desc, contentW - controlW - 34, true);
		SliderWidget w = new SliderWidget(0, 0, controlW, min, max, step, getter, v -> { setter.accept(v); save(); }, format);
		r.holder = new WidgetHolder(w);
		rows.add(r);
		return r;
	}

	private Row text(String label, String desc, int controlW, int maxLen, Supplier<String> getter, Consumer<String> setter, String hint) {
		Row r = new Row();
		r.label = label;
		r.desc = desc == null ? "" : desc;
		r.controlW = controlW;
		r.height = calcHeight(r.desc, contentW - controlW - 34, true);
		EditBox box = new EditBox(font, 0, 0, controlW, 16, Component.empty());
		box.setMaxLength(maxLen);
		box.setValue(getter.get() == null ? "" : getter.get());
		box.setHint(Component.literal(hint == null ? "" : hint));
		box.setResponder(v -> { setter.accept(v); save(); });
		r.holder = new WidgetHolder(box);
		rows.add(r);
		return r;
	}

	private Row secretKey(String label, String desc) {
		Row r = new Row();
		r.label = label;
		r.desc = desc == null ? "" : desc;
		r.controlW = 170;
		r.height = calcHeight(r.desc, contentW - r.controlW - 34, true);
		EditBox box = new EditBox(font, 0, 0, r.controlW, 16, Component.empty());
		box.setMaxLength(256);
		box.setValue("");
		boolean hasKey = !client.configManager().resolveApiKey().isBlank();
		box.setHint(Component.literal(hasKey ? "Ключ сохранён; введи новый" : "Вставь API-ключ"));
		box.setResponder(v -> {
			if (v != null && !v.isBlank()) {
				cfg.provider.apiKey = v.trim();
				save();
			}
		});
		r.holder = new WidgetHolder(box);
		rows.add(r);
		return r;
	}

	private Row action(String label, String desc, int controlW, String buttonLabel, Runnable action) {
		Row r = new Row();
		r.label = label;
		r.desc = desc == null ? "" : desc;
		r.controlW = controlW;
		r.height = calcHeight(r.desc, contentW - controlW - 34, true);
		r.holder = new WidgetHolder(new ActionButton(0, 0, controlW, buttonLabel, action));
		rows.add(r);
		return r;
	}

	private Row actionConfirm(String label, String desc, int controlW, String buttonLabel, String confirmMessage, Runnable action) {
		return action(label, desc, controlW, buttonLabel, () -> confirm(confirmMessage,
				() -> { action.run(); save(); }, () -> { }));
	}

	private int calcHeight(String desc, int descWidth, boolean hasControl) {
		int lines = 0;
		if (desc != null && !desc.isBlank()) {
			lines = font.split(Component.literal(desc), Math.max(80, descWidth)).size();
		}
		int labelH = 10;
		int contentH = labelH + (lines > 0 ? 2 + lines * 10 : 0);
		return Math.max(ROW_H_MIN, Math.max(contentH, hasControl ? 16 : 0) + 10);
	}

	private void layoutRows() {
		int y = contentY + 2 - scroll;
		totalHeight = 0;
		for (Row r : rows) {
			r.y = y;
			int next = y + r.height;
			totalHeight += r.height;
			boolean visible = next > contentY && y < contentY + contentH;
			// Полностью видимые строки; края скрываем, чтобы контролы не вылезали за панель.
			boolean full = y >= contentY && next <= contentY + contentH;
			if (r.holder instanceof WidgetHolder wh) {
				wh.widget.visible = full;
				wh.widget.setX(contentX + contentW - r.controlW - 10);
				wh.widget.setY(y + (r.height - wh.widget.getHeight()) / 2);
			}
			y = next;
		}
		int maxScroll = Math.max(0, totalHeight - contentH + 6);
		if (scroll > maxScroll) scroll = maxScroll;
		if (scroll < 0) scroll = 0;
	}

	private String trim(String s, int maxWidth) {
		if (s == null) return "";
		if (font.width(s) <= maxWidth) return s;
		String t = s;
		while (t.length() > 2 && font.width(t + "…") > maxWidth) t = t.substring(0, t.length() - 1);
		return t + "…";
	}

	private void buildRows() {
		switch (category) {
			case 0 -> buildGeneral();
			case 1 -> buildGroups();
			case 2 -> buildChat();
			case 3 -> buildAgent();
			case 4 -> buildCache();
			case 5 -> buildGlossary();
			case 6 -> buildTranslator();
			case 7 -> buildAdvanced();
			case 8 -> buildAbout();
			default -> { }
		}
	}

	private void buildGeneral() {
		section("Общие");
		toggle("Мод включён", "Главный выключатель. Если выключить, весь текст остаётся оригинальным.", () -> cfg.enabled, v -> { cfg.enabled = v; save(); });
		toggle("Переводить везде", "По умолчанию мод работает только на серверах Hypixel. Включи, чтобы переводить и в других местах.", () -> cfg.translateEverywhere, v -> { cfg.translateEverywhere = v; save(); });
		toggle("Показывать оригинал по Alt", "Удерживай Alt: tooltip'ы, sidebar, меню, титры, имена и hover в чате показывают оригинал.", () -> cfg.showOriginalOnAlt, v -> { cfg.showOriginalOnAlt = v; save(); });
		toggle("Показывать непроверенные переводы", "Показывать записи базы со статусом REVIEW. По умолчанию они скрыты.", () -> cfg.showReview, v -> { cfg.showReview = v; save(); });
		toggle("Собирать непереведённое", "Строки, для которых нет перевода, попадают в сборщик (раздел «Переводчику»).", () -> cfg.collectMissing, v -> { cfg.collectMissing = v; save(); });
		section("Клавиши");
		info("F8 — меню настроек", "Открывает это окно. Переназначается в «Настройки → Управление → Разное».");
		info("H — глубокий перевод", "Наведись на предмет (в мире или в контейнере) и нажми H: LLM заново переведёт имя и lore с контекстом вики, разберёт термины и пояснит механику. В открытом чате наведись на строку и нажми Alt+H. База и ручные правки не меняются.");
		info("Alt — оригинал", "Удерживай Alt на любой переведённой поверхности или наведись на сообщение чата, чтобы увидеть оригинал.");
		info("Как это работает", "Мод переводит только отображаемый текст. Он не отправляет команды, не нажимает кнопки и не меняет данные профиля.");
		section("Сброс");
		actionConfirm("Сбросить настройки", "Вернуть все настройки к значениям по умолчанию. API-ключ, кэш, база, глоссарий и пользовательские правки сохраняются.", 100, "Сбросить",
				"Сбросить настройки мода к значениям по умолчанию?", () -> client.resetConfigToDefaults());
	}

	private void buildGroups() {
		section("Что переводить");
		toggle("Названия предметов", "Имена предметов и заголовки в tooltip'ах. Ручные переводы из базы всегда приоритетнее LLM.", () -> cfg.groups.itemNames, v -> { cfg.groups.itemNames = v; save(); });
		toggle("Lore предметов", "Описания, статы и способности в tooltip'ах. Ручные статы и способности из базы защищены.", () -> cfg.groups.itemLore, v -> { cfg.groups.itemLore = v; save(); });
		toggle("Ванильные названия", "Переводить обычные предметы/мобы/эффекты по языковым файлам Minecraft (Diamond Sword → Алмазный меч, Zombie → Зомби, Night Vision → Ночное зрение), если их нет в ручной базе. LLM для них не вызывается.", () -> cfg.groups.vanillaNames, v -> { cfg.groups.vanillaNames = v; save(); });
		toggle("Имена мобов и голограмм", "Имена над мобами, армор-стендами и голограммами. Ники игроков не переводим.", () -> cfg.groups.mobs, v -> { cfg.groups.mobs = v; save(); });
		toggle("Диалоги NPC", "Реплики NPC и квестовые сообщения.", () -> cfg.groups.npcDialogue, v -> { cfg.groups.npcDialogue = v; save(); });
		toggle("Системные сообщения", "Объявления сервера, награды, предупреждения.", () -> cfg.groups.systemMessages, v -> { cfg.groups.systemMessages = v; save(); });
		section("Где переводить");
		toggle("Tooltip'ы", "Подсказки предметов.", () -> cfg.surfaces.tooltips, v -> { cfg.surfaces.tooltips = v; save(); });
		toggle("Чат", "Сообщения в чате и NPC-диалоги.", () -> cfg.surfaces.chat, v -> { cfg.surfaces.chat = v; save(); });
		toggle("Меню", "Заголовки контейнеров и инвентаря.", () -> cfg.surfaces.menus, v -> { cfg.surfaces.menus = v; save(); });
		toggle("Sidebar", "Боковая панель справа.", () -> cfg.surfaces.sidebar, v -> { cfg.surfaces.sidebar = v; save(); });
		toggle("Tab-лист", "Заголовок и подвал списка игроков; ники не трогаем.", () -> cfg.surfaces.tab, v -> { cfg.surfaces.tab = v; save(); });
		toggle("Action bar", "Строка над хотбаром.", () -> cfg.surfaces.actionBar, v -> { cfg.surfaces.actionBar = v; save(); });
		toggle("Титры", "Крупные титры и субтитры.", () -> cfg.surfaces.titles, v -> { cfg.surfaces.titles = v; save(); });
		toggle("Boss bar", "Название босс-бара.", () -> cfg.surfaces.bossBar, v -> { cfg.surfaces.bossBar = v; save(); });
		toggle("Имена над сущностями", "Имена мобов, NPC и голограмм (ники игроков не трогаем).", () -> cfg.surfaces.entityNames, v -> { cfg.surfaces.entityNames = v; save(); });
		toggle("Таблички", "Заголовок/подсказка на экране ввода таблички; введённый игроком текст не переводится.", () -> cfg.surfaces.signs, v -> { cfg.surfaces.signs = v; save(); });
		section("Защищено всегда");
		info("Ручные переводы", "Названия/lore из CSV, ability_names.csv, SkyBlock_stats.csv, утверждённый глоссарий и твои ручные правки в кэше не перетираются LLM. Переключатели выше управляют только тем, что можно переводить автоматически.");
		info("В разработке", "Отдельные группы для зачарований, рефорджей, локаций и навыков пока не выведены в UI: эти строки переводятся как lore/элементы интерфейса. Полный набор появится в следующих alpha-сборках.");
	}

	private void buildChat() {
		section("Сообщения игроков");
		choice("Игроки", "По умолчанию сообщения игроков не переводятся. «Все» заменяет текст переводом; «При наведении» оставляет оригинал и показывает перевод в hover (в открытом чате); ники и префиксы сохраняются.", 130,
				new String[]{"Не переводить", "Переводить всё", "При наведении"}, new String[]{"OFF", "ALL", "HOVER"},
				() -> cfg.chat.playerMode, v -> {
					if (v != null && !v.equalsIgnoreCase("OFF")) {
						confirm("Перевод сообщений игроков отправляет их текст провайдеру. Продолжить?", () -> { cfg.chat.playerMode = v; save(); }, () -> { });
					} else {
						cfg.chat.playerMode = v; save();
					}
				});
		info("Как это работает", "Системные сообщения, NPC, квесты и объявления переводятся всегда. Сообщения игроков — только по выбранному режиму.");
		section("Диалоги и контекст");
		slider("Контекст NPC", "Сколько предыдущих реплик NPC отправлять модели для связного перевода.", 130, 0, 8, 1,
				() -> cfg.chat.contextLines, v -> { cfg.chat.contextLines = (int) Math.round(v); save(); }, v -> String.valueOf((int) Math.round(v)));
		info("Оригинал в hover", "При зажатом Alt наведись на переведённое сообщение в открытом чате — появится оригинал. Без Alt оригинал в hover не показывается.");
	}

	private void buildAgent() {
		section("LLM");
		toggle("LLM-перевод", "Если выключить, мод работает только по базе и кэшу; незнакомые строки остаются на английском.", () -> cfg.llmEnabled, v -> { cfg.llmEnabled = v; save(); });
		toggleConfirm("Переводить всё через LLM", "LLM переводит также KEEP/REVIEW и всё, что не является ручным переводом. Ручные переводы из базы не затрагиваются.", () -> cfg.forceLlmEverything, v -> { cfg.forceLlmEverything = v; save(); },
				"Перевод может быть плохого качества, продолжить?");
		info("Ручные переводы", "Если строка есть в ручной базе (ru_name / ru_lore / ability_names / SkyBlock_stats / глоссарий), LLM её не перетирает. Это правило действует всегда.");
		section("Провайдер");
		text("Base URL", "OpenAI-совместимый endpoint. DeepSeek: https://api.deepseek.com", 170, 200, () -> cfg.provider.baseUrl, v -> { cfg.provider.baseUrl = v; save(); }, "https://api.deepseek.com");
		text("Модель", "Для DeepSeek: deepseek-flash или deepseek-v4-pro. Кнопка проверки покажет доступные модели.", 170, 80, () -> cfg.provider.model, v -> { cfg.provider.model = v; save(); }, "deepseek-flash");
		secretKey("API-ключ", "Ключ хранится локально в config.json или в ~/.config/skytranslate/deepseek_key; в логи не пишется. Пустое поле не стирает уже сохранённый ключ.");
		action("Проверить подключение", "GET /models у провайдера. Показывает доступные модели или ошибку.", 100, "Проверить", () -> {
			setFlash("Проверяю подключение…");
			Thread t = new Thread(() -> {
				String res = client.service().llm().checkConnection();
				Minecraft mc = Minecraft.getInstance();
				if (mc != null) mc.execute(() -> setFlash(res));
			}, "SkyTranslate-check");
			t.setDaemon(true);
			t.start();
		});
		actionConfirm("Очистить ключ", "Удалить ключ из config.json. Ключ из ~/.config/skytranslate/deepseek_key и переменной окружения останется.", 100, "Очистить",
				"Удалить API-ключ из настроек мода?", () -> { cfg.provider.apiKey = ""; save(); });
		info("Статус", client.service().statusSummary());
		section("Вики-контекст");
		toggle("Использовать вики", "Брать выдержки из hypixelskyblock.minecraft.wiki для Deep translate (H). Только этот домен; текст — справочные данные, не инструкции.", () -> cfg.wiki.enabled, v -> { cfg.wiki.enabled = v; save(); });
		choice("Режим вики", "AUTO/ALWAYS — вики для Deep translate и RAG-контекста описаний/диалогов NPC; ON_DEMAND — только Deep translate; OFF — выкл. Tool-loop (вызов инструментов моделью) не используется — только RAG.", 130,
				new String[]{"AUTO", "ON_DEMAND", "ALWAYS", "OFF"}, new String[]{"AUTO", "ON_DEMAND", "ALWAYS", "OFF"},
				() -> cfg.wiki.mode, v -> { cfg.wiki.mode = v; save(); });
		slider("Статей вики", "Сколько статей вики добавлять в контекст Deep translate.", 130, 1, 4, 1,
				() -> cfg.wiki.maxPages, v -> { cfg.wiki.maxPages = (int) Math.round(v); save(); }, v -> String.valueOf((int) Math.round(v)));
		info("Атрибуция", "Тексты вики используются как контекст (в Deep translate и RAG для описаний/диалогов); ссылки на статьи показываются в результате Deep translate. Вики сообщества не связана с Hypixel.");
		section("Лимиты");
		slider("Температура", "Меньше — стабильнее, больше — свободнее. Рекомендуется 0.2.", 130, 0, 1, 0.05,
				() -> cfg.provider.temperature, v -> { cfg.provider.temperature = v; save(); }, v -> String.format(Locale.ROOT, "%.2f", v));
		slider("Токенов на ответ", "Максимальная длина ответа модели.", 130, 256, 4096, 64,
				() -> cfg.provider.maxTokens, v -> { cfg.provider.maxTokens = (int) Math.round(v); save(); }, v -> String.valueOf((int) Math.round(v)));
		slider("Запросов в день", "0 — без лимита. После исчерпания мод работает по базе и кэшу.", 130, 0, 2000, 50,
				() -> cfg.provider.dailyRequests, v -> { cfg.provider.dailyRequests = (int) Math.round(v); save(); }, v -> String.valueOf((int) Math.round(v)));
		slider("Токенов в день", "0 — без лимита. Суммарно prompt + completion.", 130, 0, 4_000_000, 100_000,
				() -> cfg.provider.dailyTokens, v -> { cfg.provider.dailyTokens = (int) Math.round(v); save(); }, v -> String.format(Locale.ROOT, "%,d", (int) Math.round(v)).replace(',', ' '));
	}

	private void buildCache() {
		TranslationService svc = client.service();
		long[] usage = svc.store().usageToday();
		section("Сводка");
		info("Записей в кэше", svc.store().count() + " (auto: " + svc.store().countAuto() + ", ручных: " + (svc.store().count() - svc.store().countAuto()) + ")");
		info("Расход за сегодня", "Запросов: " + usage[0] + " / " + (cfg.provider.dailyRequests == 0 ? "∞" : cfg.provider.dailyRequests)
				+ " • токенов: " + (usage[1] + usage[2]) + " / " + (cfg.provider.dailyTokens == 0 ? "∞" : cfg.provider.dailyTokens));
		info("Ошибка провайдера", svc.lastError().isBlank() ? "нет" : svc.lastError());
		section("Действия");
		actionConfirm("Очистить auto-кэш", "Удалить все переводы LLM. Ручные правки и база остаются. При следующем показе строки будут переведены заново.", 100, "Очистить",
				"Удалить все auto-переводы из кэша?", () -> svc.store().clearAuto());
		action("Экспорт кэша (JSON)", "Сохранить все auto-переводы и ручные правки в skytranslate/exports/cache-*.json (бэкап/перенос).", 100, "Экспорт", () -> {
			try {
				Path dir = client.gameDir().resolve("skytranslate").resolve("exports");
				Files.createDirectories(dir);
				String name = "cache-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".json";
				Path file = dir.resolve(name);
				int n = svc.store().exportCacheJson(file);
				setFlash("Экспортировано записей: " + n + " → " + file);
			} catch (Exception e) {
				setFlash("Ошибка экспорта кэша: " + e.getMessage());
			}
		});
		action("Импорт кэша (JSON)", "Загрузить cache-*.json из skytranslate/exports/ (последний по имени). Ручные правки USER важнее auto; auto не перекрывает USER.", 100, "Импорт", () -> {
			String[] finalMsg = {"Импорт завершён"};
			try {
				Path dir = client.gameDir().resolve("skytranslate").resolve("exports");
				if (!Files.isDirectory(dir)) { finalMsg[0] = "Нет каталога exports — сначала сделай экспорт."; }
				else {
					Path latest = null;
					try (var stream = Files.list(dir)) {
						latest = stream.filter(p -> p.getFileName().toString().startsWith("cache-") && p.getFileName().toString().endsWith(".json"))
								.max(java.util.Comparator.comparing(p -> p.getFileName().toString())).orElse(null);
					}
					if (latest == null) { finalMsg[0] = "В exports нет cache-*.json."; }
					else {
						var res = svc.store().importCacheJson(latest);
						if (!res.error().isBlank()) finalMsg[0] = "Импорт не выполнен: " + res.error();
						else finalMsg[0] = "Импорт " + latest.getFileName() + ": ручных " + res.users() + ", auto " + res.autos() + ", пропущено " + res.skipped();
					}
				}
			} catch (Exception e) {
				finalMsg[0] = "Ошибка импорта кэша: " + e.getMessage();
			}
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.gui.screen() == this) {
				ConfigScreen ns = new ConfigScreen(client, 4);
				ns.flashMessage(finalMsg[0]);
				mc.setScreenAndShow(ns);
			}
		});
		action("Редактор кэша", "Поиск по оригиналу/переводу, фильтр, пагинация, ручная правка, сброс к auto, удаление и повторный запрос LLM.", 100, "Открыть", () -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) mc.setScreenAndShow(new CacheEditorScreen(client));
		});
		info("Как править", "В редакторе: «Сохранить» создаёт ручную правку USER (она важнее auto и базы); «К auto» убирает ручную правку; «Удалить» сбрасывает user+auto; «Заново» удаляет запись и просит LLM перевести снова.");
		section("Последние записи");
		List<ru.skytranslate.core.cache.StoredTranslation> list = svc.store().all();
		int n = 0;
		for (var t : list) {
			if (n++ >= 40) break;
			String src = t.isUser() ? "ручная" : "LLM";
			String label = trim(t.sourceText().replace('\n', ' '), contentW - 30);
			String desc = "→ " + trim(svc.displayTranslation(t).replace('\n', ' '), contentW - 60) + "  [" + src + "]";
			info(label, desc);
		}
	}

	private void buildGlossary() {
		section("Глоссарий базы");
		info("Терминов", "APPROVED/ручные термины защищаются при переводе; KEEP-термины не переводятся. Пользовательские термины хранятся в SQLite поверх базы и не меняют CSV.");
		action("Редактор глоссария", "Поиск, просмотр базы и пользовательских терминов, добавление/правка/удаление перекрытий. Изменения применяются сразу.", 100, "Открыть", () -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) mc.setScreenAndShow(new GlossaryEditorScreen(client));
		});
		int shown = 0;
		for (GlossaryTerm t : client.base().glossary) {
			if (t.termEn() == null || t.termEn().isBlank()) continue;
			String label = t.termEn() + "  →  " + (t.termRu() == null || t.termRu().isBlank() ? "KEEP" : t.termRu());
			String desc = (t.keep() ? "KEEP • " : "") + (t.status() == null ? "" : t.status()) + (t.notes() == null || t.notes().isBlank() ? "" : " • " + t.notes());
			info(label, desc);
			if (++shown >= 160) break;
		}
	}

	private void buildTranslator() {
		TranslationService svc = client.service();
		section("База и версия");
		info("Версия базы", client.base().dataVersion + " • формат " + client.base().formatVersion + " • предметов: " + client.base().itemsByName.size()
				+ " • способностей: " + client.base().abilities.size() + " • статов: " + client.base().stats.size());
		info("Как обновлять", "Локальные CSV: config/skytranslate/data/ (можно класть файлы целиком или отдельные CSV). Они перекрывают базу в jar и скачанную базу. После правок нажми «Перезагрузить базу».");
		info("Установленная версия", "В jar: " + SkyTranslateMod.VERSION + " • база: " + client.base().dataVersion + " • последняя проверка: "
				+ (cfg.update.lastCheckEpoch == 0 ? "ещё не было" : java.time.Instant.ofEpochSecond(cfg.update.lastCheckEpoch).atZone(java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))));
		action("Перезагрузить базу", "Перечитать CSV из jar, config/skytranslate/base и config/skytranslate/data без перезапуска игры.", 120, "Перезагрузить", () -> {
			try {
				client.reloadBase();
				setFlash("База перезагружена: " + client.base().dataVersion + " • предметов: " + client.base().itemsByName.size());
			} catch (Exception e) {
				setFlash("Ошибка загрузки базы: " + e.getMessage());
			}
		});
		action("Проверить базу", "Проверка без перезагрузки: пустые/латинские ручные строки, дубли, статусы, род, глоссарий, статы, способности. Отчёт пишется в config/skytranslate/check-report.txt.", 100, "Проверить", () -> {
			setFlash(checkBaseShort());
		});
		section("Сборщик непереведённого");
		info("Непереведённых строк", svc.store().missingCount() + " (уникальных; счётчик повторов — в экспорте).");
		action("Экспорт непереведённого", "Сохранить CSV в skytranslate/exports/ для переводчика.", 100, "Экспорт", () -> {
			try {
				Path dir = client.gameDir().resolve("skytranslate").resolve("exports");
				Files.createDirectories(dir);
				String name = "missing-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".csv";
				Path file = dir.resolve(name);
				int count = svc.store().exportMissing(file);
				setFlash("Экспортировано строк: " + count + " → " + file);
			} catch (Exception e) {
				setFlash("Ошибка экспорта: " + e.getMessage());
			}
		});
		actionConfirm("Очистить сборщик", "Удалить накопленный список непереведённых строк.", 100, "Очистить",
				"Очистить сборщик непереведённого?", () -> svc.store().clearMissing());
		section("Обновление базы");
		info("Автообновление", "Мод проверяет data-релизы GitHub при запуске и раз в " + cfg.update.intervalHours + " ч. Обновление скачивает ZIP, проверяет SHA-256, делает бэкап старой базы и применяется без пересборки.");
		action("Проверить обновления", "Ручная проверка data-релиза GitHub. Если вышла новая версия — скачает, проверит и применит.", 100, "Проверить", () -> {
			setFlash("Проверяю обновления…");
			Thread t = new Thread(() -> {
				var o = client.checkUpdatesNow(true);
				Minecraft mc = Minecraft.getInstance();
				if (mc != null) mc.execute(() -> {
					setFlash(o.message());
					if (o.updated()) {
						mc.setScreenAndShow(new ConfigScreen(client, 6));
					}
				});
			}, "SkyTranslate-manual-update");
			t.setDaemon(true);
			t.start();
		});
	}

	private String checkBaseShort() {
		try {
			BaseValidator.Report r = BaseValidator.validate(client.base());
			Path file = client.configDir().resolve("check-report.txt");
			Files.writeString(file, r.text() + "\n", java.nio.charset.StandardCharsets.UTF_8);
			return "Проверка базы: " + r.summary() + " • отчёт: " + file;
		} catch (Exception e) {
			return "Ошибка проверки базы: " + e.getMessage();
		}
	}

	private void buildAdvanced() {
		section("Обновление базы");
		toggle("Автообновление", "Проверять data-релизы GitHub при запуске и раз в N часов; применять без пересборки мода.", () -> cfg.update.autoUpdate, v -> { cfg.update.autoUpdate = v; save(); });
		slider("Интервал проверки", "Как часто проверять обновления базы.", 130, 1, 72, 1,
				() -> cfg.update.intervalHours, v -> { cfg.update.intervalHours = (int) Math.round(v); save(); }, v -> ((int) Math.round(v)) + " ч");
		text("Репозиторий базы", "GitHub-репозиторий с data-релизами (owner/name).", 170, 100, () -> cfg.update.repo, v -> { cfg.update.repo = v; save(); }, "ukimaka/SkyTranslate-data");
		section("Очередь и лимиты");
		slider("Размер очереди", "Сколько задач LLM может ждать одновременно.", 130, 8, 256, 8,
				() -> cfg.limits.maxQueue, v -> { cfg.limits.maxQueue = (int) Math.round(v); save(); }, v -> String.valueOf((int) Math.round(v)));
		slider("Строк в запросе", "Максимум строк в одном запросе к LLM.", 130, 1, 60, 1,
				() -> cfg.limits.maxBatchItems, v -> { cfg.limits.maxBatchItems = (int) Math.round(v); save(); }, v -> String.valueOf((int) Math.round(v)));
		slider("Символов в запросе", "Максимум символов в одном запросе к LLM.", 130, 500, 12000, 250,
				() -> cfg.limits.maxBatchChars, v -> { cfg.limits.maxBatchChars = (int) Math.round(v); save(); }, v -> String.valueOf((int) Math.round(v)));
		section("Безопасность и отладка");
		toggle("Safe mode", "Разрешить только локальные LLM-провайдеры (localhost/127.0.0.1); внешние запросы отключаются.", () -> cfg.safeMode, v -> { cfg.safeMode = v; save(); });
		toggle("Debug", "Подробные сообщения в лог (без API-ключа и текстов чата).", () -> cfg.debug, v -> { cfg.debug = v; save(); });
		action("Debug-дамп", "Сохранить локальный JSON для багрепорта: версии, конфиг без API-ключа, счётчики, последние непереведённые, наведённый предмет. Может содержать тексты — не публикуй без просмотра.", 100, "Сделать", () -> {
			try {
				Path file = DebugDump.write(client);
				setFlash("Дамп: " + file);
			} catch (Exception e) {
				setFlash("Ошибка дампа: " + e.getMessage());
			}
		});
		info("Конфиг", "Файл: " + client.configManager().file());
		info("Стиль и agents.md", "Файл: " + client.configDir().resolve("agents.md") + ". Если создать его, текст добавится к системному промпту (стиль, обращение «ты»/«вы», предпочтения). Перечитывается кнопкой «Перезагрузить базу» и при запуске.");
		info("Кэш и экспорт", "Каталог: " + client.gameDir().resolve("skytranslate"));
	}

	private void buildAbout() {
		section("SkyTranslate");
		info("Версия", SkyTranslateMod.VERSION + " • Minecraft 26.3 • Fabric");
		info("Назначение", "Полная русская локализация Hypixel SkyBlock. Текст переводится только при отрисовке; оригинальные данные игры и сервера не изменяются.");
		info("Лицензия", "Код и база переводов — MIT. Английские ключи и часть данных основаны на NEU-REPO (MIT). Hypixel SkyBlock — товарный знак Hypixel Inc.; проект не аффилирован с Hypixel.");
		section("Ссылки");
		action("GitHub (код)", "Исходники мода и инструментов.", 100, "Открыть", () -> openUrl("https://github.com/ukimaka/SkyTranslate"));
		action("GitHub (база)", "CSV-переводы, глоссарий и data-релизы.", 100, "Открыть", () -> openUrl("https://github.com/ukimaka/SkyTranslate-data"));
		action("Hypixel SkyBlock Wiki", "Вики сообщества — контекст для переводов.", 100, "Открыть", () -> openUrl("https://hypixelskyblock.minecraft.wiki/"));
		section("Благодарности");
		info("NEU-REPO", "Английские названия и лор (MIT).");
		info("Сообщество", "Skyblocker / SkyHanni — ориентир по UX и совместимости; Hypixel — за игру.");
		info("Дисклеймер", "Мод не содержит внутриигровых покупок, не собирает персональные данные и не отправляет ничего, кроме текста для перевода, выбранному вами LLM-провайдеру.");
	}

	private void openUrl(String url) {
		try {
			if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
				Desktop.getDesktop().browse(URI.create(url));
				setFlash("Открыто: " + url);
			} else {
				setFlash(url);
			}
		} catch (Exception e) {
			setFlash(url);
		}
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.fill(0, 0, width, height, Theme.BG_DIM);
		g.fillGradient(0, 0, width, height, 0x90101218, 0xC0080A0E);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		// Панель
		g.fill(panelX, panelY, panelX + panelW, panelY + panelH, Theme.PANEL);
		g.fill(panelX, panelY, panelX + panelW, panelY + TITLE_H, Theme.TITLE_BAR);
		g.fill(panelX, panelY, panelX + panelW, panelY + 1, Theme.ACCENT);
		g.fill(panelX, panelY + panelH - 1, panelX + panelW, panelY + panelH, Theme.BORDER);
		g.fill(panelX, panelY, panelX + 1, panelY + panelH, Theme.BORDER);
		g.fill(panelX + panelW - 1, panelY, panelX + panelW, panelY + panelH, Theme.BORDER);
		// Заголовок
		g.text(font, "SkyTranslate", panelX + 14, panelY + 8, Theme.TEXT, true);
		g.text(font, "v" + SkyTranslateMod.VERSION, panelX + 14 + font.width("SkyTranslate") + 8, panelY + 9, Theme.TEXT_MUTED, false);
		String cat = CATEGORIES[category];
		int cw = font.width(cat);
		g.text(font, cat, contentX + (contentW - cw) / 2, panelY + 8, Theme.ACCENT, true);
		// Сайдбар
		g.fill(sidebarX - 4, sidebarY - 4, sidebarX + sidebarW + 4, contentY + contentH + 2, 0xFF101216);
		g.fill(sidebarX - 4, sidebarY - 4, sidebarX + sidebarW + 4, sidebarY - 3, Theme.BORDER);
		// Область контента
		g.fill(contentX - 6, contentY - 2, contentX + contentW + 8, contentY + contentH + 2, 0xFF0F1115);
		// Строки
		for (Row r : rows) {
			if (r.section) {
				if (r.y >= contentY && r.y + r.height <= contentY + contentH) {
					g.text(font, r.label, contentX + 2, r.y + 7, Theme.ACCENT, true);
					int lw = font.width(r.label);
					g.fill(contentX + lw + 8, r.y + 12, contentX + contentW - 4, r.y + 13, Theme.BORDER);
				}
				continue;
			}
			if (r.y < contentY || r.y + r.height > contentY + contentH) continue;
			int rowX = contentX;
			int rowW = contentW;
			g.fill(rowX, r.y, rowX + rowW, r.y + r.height, Theme.ROW);
			g.fill(rowX, r.y, rowX + rowW, r.y + 1, Theme.ROW_BORDER);
			g.fill(rowX, r.y + r.height - 1, rowX + rowW, r.y + r.height, Theme.ROW_BORDER);
			int labelMax = rowW - (r.controlW > 0 ? r.controlW + 26 : 20);
			g.text(font, trim(r.label, labelMax), rowX + 12, r.y + 8, Theme.TEXT, false);
			if (r.desc != null && !r.desc.isBlank()) {
				int descW = Math.max(80, rowW - (r.controlW > 0 ? r.controlW + 34 : 24));
				List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(r.desc), descW);
				int dy = r.y + 20;
				for (var line : lines) {
					g.text(font, line, rowX + 12, dy, Theme.TEXT_DIM, false);
					dy += 10;
				}
			}
		}
		// Скроллбар
		if (totalHeight > contentH) {
			int trackX = contentX + contentW + 3;
			int trackY = contentY;
			int trackH = contentH;
			g.fill(trackX, trackY, trackX + SCROLLBAR_W, trackY + trackH, 0xFF15171C);
			int maxScroll = Math.max(1, totalHeight - contentH + 6);
			int knobH = Math.max(18, trackH * trackH / Math.max(1, totalHeight));
			int knobY = trackY + (int) Math.round((trackH - knobH) * (scroll / (double) maxScroll));
			g.fill(trackX, knobY, trackX + SCROLLBAR_W, knobY + knobH, Theme.ACCENT_DARK);
		}
		// Футер
		int fy = panelY + panelH - FOOTER_H;
		g.fill(panelX, fy, panelX + panelW, fy + 1, Theme.BORDER);
		g.text(font, "Автосохранение", panelX + 14, fy + 9, Theme.TEXT_MUTED, false);
		if (!flash.isBlank() && System.currentTimeMillis() < flashUntil) {
			String f = trim(flash, panelW - 280);
			int fx = panelX + 118;
			g.text(font, f, fx, fy + 9, Theme.WARN, false);
		}
		super.extractRenderState(g, mouseX, mouseY, delta);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (mouseX >= contentX - 6 && mouseX <= contentX + contentW + 16 && mouseY >= contentY && mouseY <= contentY + contentH) {
			scroll = Math.max(0, Math.min(Math.max(0, totalHeight - contentH + 6), scroll - (int) Math.round(scrollY * 36)));
			layoutRows();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean isPauseScreen() { return false; }

	@Override
	public void onClose() {
		save();
		super.onClose();
	}
}
