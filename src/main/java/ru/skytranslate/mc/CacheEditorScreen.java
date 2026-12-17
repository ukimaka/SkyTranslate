package ru.skytranslate.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.skytranslate.core.cache.StoredTranslation;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.mc.ui.ActionButton;
import ru.skytranslate.mc.ui.CacheRow;
import ru.skytranslate.mc.ui.ChoiceWidget;
import ru.skytranslate.mc.ui.ConfirmDialog;
import ru.skytranslate.mc.ui.Theme;
import ru.skytranslate.mc.ui.UiDraw;

import java.util.ArrayList;
import java.util.List;

/**
 * Редактор кэша: поиск, фильтр, пагинация, просмотр оригинала/перевода,
 * сохранение ручной правки, сброс ручной правки к auto, удаление и повторный запрос к LLM.
 */
public final class CacheEditorScreen extends Screen {
	private static final int PAGE_SIZE = 9;
	private static final int ROW_H = 35;

	private final SkyTranslateClient client;
	private int panelX, panelY, panelW, panelH;
	private int listX, listY, listW, detailX, detailY, detailW;
	private String query = "";
	private String filter = "ALL";
	private int page = 0;
	private String selectedKey = null;
	private String status = "";
	private long statusUntil = 0;

	private EditBox search;
	private ChoiceWidget filterWidget;
	private ActionButton prevBtn, nextBtn, saveBtn, autoBtn, deleteBtn, retryBtn, backBtn;
	private MultiLineEditBox editor;
	private final List<StoredTranslation> view = new ArrayList<>();
	private final List<CacheRow> rows = new ArrayList<>();

	public CacheEditorScreen(SkyTranslateClient client) {
		super(Component.literal("Редактор кэша"));
		this.client = client;
	}

	@Override
	protected void init() {
		panelW = Math.min(width - 16, 760);
		panelH = Math.min(height - 16, 430);
		panelX = (width - panelW) / 2;
		panelY = (height - panelH) / 2;
		listX = panelX + 10;
		listY = panelY + 60;
		listW = 350;
		detailX = panelX + 372;
		detailY = panelY + 60;
		detailW = panelX + panelW - 12 - detailX;

		search = new EditBox(font, panelX + 12, panelY + 36, 280, 16, Component.empty());
		search.setHint(Component.literal("Поиск по оригиналу и переводу…"));
		search.setMaxLength(160);
		search.setValue(query);
		search.setResponder(v -> { query = v == null ? "" : v; page = 0; rebuildList(); });
		addRenderableWidget(search);

		filterWidget = new ChoiceWidget(panelX + 302, panelY + 36, 100,
				new String[]{"Все", "Ручные", "Нейросеть"}, new String[]{"ALL", "USER", "LLM"},
				() -> filter, v -> { filter = v; page = 0; rebuildList(); });
		addRenderableWidget(filterWidget);

		prevBtn = new ActionButton(panelX + panelW - 112, panelY + 36, 24, 16, "‹", () -> { if (page > 0) { page--; rebuildList(); } });
		nextBtn = new ActionButton(panelX + panelW - 38, panelY + 36, 24, 16, "›", () -> { page++; rebuildList(); });
		addRenderableWidget(prevBtn);
		addRenderableWidget(nextBtn);

		editor = MultiLineEditBox.builder()
				.setX(detailX)
				.setY(detailY + 80)
				.setShowBackground(true)
				.setShowDecorations(true)
				.setTextColor(Theme.TEXT)
				.setCursorColor(Theme.ACCENT)
				.setTextShadow(false)
				.setPlaceholder(Component.literal("Перевод…"))
				.build(font, detailW, 104, Component.empty());
		editor.setCharacterLimit(4000);
		editor.visible = false;
		addRenderableWidget(editor);

		int by = detailY + 230;
		int bw = 82;
		saveBtn = new ActionButton(detailX, by, bw, 16, "Сохранить", this::saveSelected);
		autoBtn = new ActionButton(detailX + bw + 6, by, 112, 16, "К автоматическому", this::resetToAuto);
		deleteBtn = new ActionButton(detailX + bw + 6 + 118, by, 76, 16, "Удалить", this::deleteSelected);
		retryBtn = new ActionButton(detailX + bw + 6 + 118 + 82, by, 76, 16, "Заново", this::retrySelected);
		addRenderableWidget(saveBtn);
		addRenderableWidget(autoBtn);
		addRenderableWidget(deleteBtn);
		addRenderableWidget(retryBtn);

		backBtn = new ActionButton(panelX + 12, panelY + panelH - 24, 82, 18, "Назад", () -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) mc.setScreenAndShow(new ConfigScreen(client, 3));
		});
		addRenderableWidget(backBtn);
		rebuildList();
	}

	private StoredTranslation selected() {
		if (selectedKey == null) return null;
		return client.store().get(selectedKey);
	}

	private StoredTranslation findEntry(String kindId, String sourceText, boolean user) {
		for (StoredTranslation t : client.store().search("", 0)) {
			if (t.isUser() == user && t.kind().equals(kindId) && t.sourceText().equals(sourceText)) return t;
		}
		return null;
	}

	private void rebuildList() {
		for (CacheRow r : rows) removeWidget(r);
		rows.clear();
		List<StoredTranslation> all = client.store().search(query, 0);
		view.clear();
		for (StoredTranslation t : all) {
			if ("USER".equals(filter) && !t.isUser()) continue;
			if ("LLM".equals(filter) && t.isUser()) continue;
			view.add(t);
		}
		int pages = Math.max(1, (view.size() + PAGE_SIZE - 1) / PAGE_SIZE);
		page = Math.max(0, Math.min(page, pages - 1));
		int start = page * PAGE_SIZE;
		int end = Math.min(view.size(), start + PAGE_SIZE);
		for (int i = start; i < end; i++) {
			final StoredTranslation t = view.get(i);
			CacheRow row = new CacheRow(listX, listY + (i - start) * ROW_H, listW, t.sourceText(), client.service().displayTranslation(t), t.isUser(),
					() -> t.cacheKey().equals(selectedKey),
					() -> { selectedKey = t.cacheKey(); updateDetail(); });
			rows.add(row);
			addRenderableWidget(row);
		}
		if (selectedKey != null && view.stream().noneMatch(t -> t.cacheKey().equals(selectedKey))) {
			selectedKey = null;
		}
		StoredTranslation sel = selected();
		if (sel != null) selectedKey = sel.cacheKey();
		updateDetail();
	}

	private void updateDetail() {
		StoredTranslation sel = selected();
		boolean has = sel != null;
		editor.visible = has;
		if (has) {
			String shown = client.service().displayTranslation(sel);
			if (!editor.getValue().equals(shown)) editor.setValue(shown);
		} else {
			editor.setValue("");
		}
		// Длинный перевод показываем с начала, а не прокрученным к концу.
		editor.setScrollAmount(0);
		saveBtn.active = has;
		autoBtn.active = has && sel.isUser();
		deleteBtn.active = has;
		retryBtn.active = has;
	}

	private void setStatus(String s) {
		status = s == null ? "" : s;
		statusUntil = System.currentTimeMillis() + 6000L;
	}

	private void saveSelected() {
		StoredTranslation sel = selected();
		if (sel == null) return;
		String text = editor.getValue() == null ? "" : editor.getValue().trim();
		if (text.isEmpty()) { setStatus("Пустой перевод не сохранён — используйте «Удалить»."); return; }
		TranslationKind kind = TranslationKind.fromId(sel.kind());
		if (kind == null) { setStatus("Неизвестный тип строки — сохранение невозможно."); return; }
		if (client.service().saveUser(kind, sel.sourceText(), text)) {
			StoredTranslation u = findEntry(kind.id, sel.sourceText(), true);
			if (u != null) selectedKey = u.cacheKey();
			setStatus("Сохранено как ручная правка.");
			rebuildList();
		} else {
			setStatus("Не удалось сохранить.");
		}
	}

	private void resetToAuto() {
		StoredTranslation sel = selected();
		if (sel == null || !sel.isUser()) return;
		TranslationKind kind = TranslationKind.fromId(sel.kind());
		if (kind == null) return;
		client.service().forget(kind, sel.sourceText());
		StoredTranslation a = findEntry(kind.id, sel.sourceText(), false);
		selectedKey = a == null ? null : a.cacheKey();
		setStatus(a == null ? "Ручная правка удалена; автоматического перевода и базы нет." : "Ручная правка удалена; показан автоматический перевод.");
		rebuildList();
	}

	private void deleteSelected() {
		StoredTranslation sel = selected();
		if (sel == null) return;
		TranslationKind kind = TranslationKind.fromId(sel.kind());
		if (kind == null) return;
		client.service().deleteEntry(kind, sel.sourceText());
		selectedKey = null;
		setStatus("Запись удалена (ручная правка и автоматический перевод). При следующем показе строка будет переведена заново.");
		rebuildList();
	}

	private void retrySelected() {
		StoredTranslation sel = selected();
		if (sel == null) return;
		TranslationKind kind = TranslationKind.fromId(sel.kind());
		if (kind == null) return;
		Minecraft mc = Minecraft.getInstance();
		if (mc == null) return;
		if (sel.isUser()) {
			mc.setScreenAndShow(new ConfirmDialog(client, "Удалить ручную правку и запросить новый перевод нейросети?", () -> {
				doRetry(kind, sel.sourceText());
				Minecraft m = Minecraft.getInstance();
				if (m != null) m.setScreenAndShow(new CacheEditorScreen(client));
			}, () -> {
				Minecraft m = Minecraft.getInstance();
				if (m != null) m.setScreenAndShow(new CacheEditorScreen(client));
			}));
		} else {
			doRetry(kind, sel.sourceText());
			String kindId = sel.kind();
			Thread t = new Thread(() -> {
				try { Thread.sleep(3000L); } catch (InterruptedException ignored) { }
				Minecraft m = Minecraft.getInstance();
				if (m != null) m.execute(() -> {
					if (m.gui.screen() == this) {
						StoredTranslation e = findEntry(kindId, sel.sourceText(), false);
						if (e != null) selectedKey = e.cacheKey();
						rebuildList();
					}
				});
			}, "SkyTranslate-cache-refresh");
			t.setDaemon(true);
			t.start();
		}
	}

	private void doRetry(TranslationKind kind, String source) {
		client.service().deleteEntry(kind, source);
		client.service().translate(kind, source, null);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.fill(0, 0, width, height, Theme.BG_DIM);
		g.fillGradient(0, 0, width, height, 0x90101218, 0xC0080A0E);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.fill(panelX, panelY, panelX + panelW, panelY + panelH, Theme.PANEL);
		g.fill(panelX, panelY, panelX + panelW, panelY + 26, Theme.TITLE_BAR);
		g.fill(panelX, panelY, panelX + panelW, panelY + 1, Theme.ACCENT);
		g.fill(panelX, panelY + panelH - 1, panelX + panelW, panelY + panelH, Theme.BORDER);
		g.fill(panelX, panelY, panelX + 1, panelY + panelH, Theme.BORDER);
		g.fill(panelX + panelW - 1, panelY, panelX + panelW, panelY + panelH, Theme.BORDER);
		g.text(font, "Редактор кэша", panelX + 14, panelY + 8, Theme.TEXT, true);
		g.text(font, "записей: " + view.size(), panelX + 14 + font.width("Редактор кэша") + 10, panelY + 9, Theme.TEXT_MUTED, false);
		int pages = Math.max(1, (view.size() + PAGE_SIZE - 1) / PAGE_SIZE);
		String pg = (page + 1) + " / " + pages;
		int pgW = font.width(pg);
		int pgCenter = panelX + panelW - 63;
		g.text(font, pg, pgCenter - pgW / 2, panelY + 40, Theme.TEXT_DIM, false);
		// Список
		g.fill(listX - 4, listY - 4, listX + listW + 4, listY + PAGE_SIZE * ROW_H + 4, 0xFF101216);
		g.fill(listX - 4, listY - 4, listX + listW + 4, listY - 3, Theme.BORDER);
		if (view.isEmpty()) {
			g.text(font, "Ничего не найдено", listX + 12, listY + 14, Theme.TEXT_MUTED, false);
			g.text(font, "Измените поиск или фильтр.", listX + 12, listY + 28, Theme.TEXT_MUTED, false);
		}
		// Детали
		g.fill(detailX - 8, listY - 4, detailX - 7, listY + PAGE_SIZE * ROW_H + 4, Theme.BORDER);
		StoredTranslation sel = selected();
		if (sel == null) {
			g.text(font, "Выберите запись слева", detailX, detailY + 16, Theme.TEXT_MUTED, false);
			g.text(font, "Поиск идёт по оригиналу и переводу.", detailX, detailY + 30, Theme.TEXT_MUTED, false);
		} else {
			g.text(font, "Оригинал", detailX, detailY, Theme.ACCENT, true);
			List<net.minecraft.util.FormattedCharSequence> src = font.split(Component.literal(sel.sourceText().replace('\n', ' ')), detailW);
			int yy = detailY + 14;
			for (int i = 0; i < Math.min(4, src.size()); i++) {
				g.text(font, src.get(i), detailX, yy, Theme.TEXT, false);
				yy += 10;
			}
			if (src.size() > 4) g.text(font, "…", detailX, yy, Theme.TEXT_MUTED, false);
			g.text(font, "Перевод", detailX, detailY + 66, Theme.ACCENT, true);
			String model = sel.model() == null || sel.model().isBlank() ? "" : "  •  " + sel.model();
			g.text(font, UiDraw.trim(font, "Тип: " + kindRu(sel.kind()) + "  •  " + (sel.isUser() ? "ручная правка" : "автоматический перевод") + model, detailW), detailX, detailY + 190, Theme.TEXT_MUTED, false);
			g.text(font, UiDraw.trim(font, "Сохранить — ручная правка; «К автоматическому» — убрать.", detailW), detailX, detailY + 202, Theme.TEXT_MUTED, false);
			g.text(font, UiDraw.trim(font, "«Удалить» — сбросить всё; «Заново» — спросить нейросеть.", detailW), detailX, detailY + 213, Theme.TEXT_MUTED, false);
		}
		if (!status.isBlank() && System.currentTimeMillis() < statusUntil) {
			g.text(font, status, panelX + 104, panelY + panelH - 20, Theme.WARN, false);
		}
		g.fill(panelX, panelY + panelH - 28, panelX + panelW, panelY + panelH - 27, Theme.BORDER);
		g.text(font, "Esc — назад", panelX + panelW - 96, panelY + panelH - 18, Theme.TEXT_MUTED, false);
		super.extractRenderState(g, mouseX, mouseY, delta);
	}

	/** Понятное русское название вида строки для строки «Тип». */
	private static String kindRu(String id) {
		return switch (id == null ? "" : id) {
			case "item_name" -> "название предмета";
			case "item_lore", "lore_line" -> "описание предмета";
			case "ability" -> "способность";
			case "stat" -> "характеристика";
			case "enchantment" -> "зачарование";
			case "reforge" -> "рефордж";
			case "rarity" -> "редкость";
			case "ui" -> "интерфейс";
			case "menu_title" -> "заголовок меню";
			case "sidebar" -> "scoreboard";
			case "tab" -> "список игроков";
			case "action_bar" -> "строка над хотбаром";
			case "title" -> "титр";
			case "boss_bar" -> "босс-бар";
			case "npc_name" -> "имя NPC";
			case "mob_name" -> "имя моба";
			case "location" -> "название локации";
			case "sign" -> "табличка";
			case "chat_npc" -> "сообщение NPC";
			case "chat_system" -> "системное сообщение";
			case "quest" -> "квест";
			case "player_chat" -> "сообщение игрока";
			default -> id == null || id.isBlank() ? "строка" : id;
		};
	}

	@Override
	public boolean isPauseScreen() { return false; }

	@Override
	public void onClose() {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) mc.setScreenAndShow(new ConfigScreen(client, 3));
	}
}
