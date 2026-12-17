package ru.skytranslate.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.skytranslate.core.data.GlossaryTerm;
import ru.skytranslate.core.data.UserGlossaryTerm;
import ru.skytranslate.mc.ui.ActionButton;
import ru.skytranslate.mc.ui.CacheRow;
import ru.skytranslate.mc.ui.ChoiceWidget;
import ru.skytranslate.mc.ui.Theme;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Редактор глоссария: просмотр базы + пользовательский слой поверх (SQLite).
 * Изменение базового термина создаёт перекрытие, сам CSV не меняется; пользовательский термин можно удалить.
 */
public final class GlossaryEditorScreen extends Screen {
	private static final int PAGE_SIZE = 9;
	private static final int ROW_H = 35;

	private final SkyTranslateClient client;
	private int panelX, panelY, panelW, panelH;
	private int listX, listY, listW, detailX, detailY, detailW;
	private String query = "";
	private String filter = "ALL";
	private int page = 0;
	private String status = "";
	private long statusUntil = 0;
	private boolean newMode = false;
	private String selectedKey = null;
	private boolean keepValue = false;
	private final List<TermView> view = new ArrayList<>();
	private final List<CacheRow> rows = new ArrayList<>();

	private EditBox search, termEn, termRu, notes;
	private ChoiceWidget filterWidget, keepChoice;
	private ActionButton prevBtn, nextBtn, saveBtn, deleteBtn, newBtn, backBtn;

	private record TermView(String en, String ru, boolean keep, String notes, boolean user) {
		String key() { return en.toLowerCase(Locale.ROOT); }
	}

	public GlossaryEditorScreen(SkyTranslateClient client) {
		super(Component.literal("Редактор глоссария"));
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
		search.setHint(Component.literal("Поиск термина или перевода…"));
		search.setMaxLength(160);
		setFieldFromStart(search, query);
		search.setResponder(v -> { query = v == null ? "" : v; page = 0; rebuildList(); });
		addRenderableWidget(search);

		filterWidget = new ChoiceWidget(panelX + 302, panelY + 36, 110,
				new String[]{"Все", "Пользовательские"}, new String[]{"ALL", "USER"},
				() -> filter, v -> { filter = v; page = 0; rebuildList(); });
		addRenderableWidget(filterWidget);

		prevBtn = new ActionButton(panelX + panelW - 112, panelY + 36, 24, 16, "‹", () -> { if (page > 0) { page--; rebuildList(); } });
		nextBtn = new ActionButton(panelX + panelW - 38, panelY + 36, 24, 16, "›", () -> { page++; rebuildList(); });
		addRenderableWidget(prevBtn);
		addRenderableWidget(nextBtn);

		// Поля деталей
		termEn = new EditBox(font, detailX, detailY + 14, detailW, 16, Component.empty());
		termEn.setMaxLength(120);
		termEn.setHint(Component.literal("Например: Kuudra"));
		addRenderableWidget(termEn);
		termRu = new EditBox(font, detailX, detailY + 54, detailW, 16, Component.empty());
		termRu.setMaxLength(200);
		termRu.setHint(Component.literal("Русский перевод"));
		addRenderableWidget(termRu);
		keepChoice = new ChoiceWidget(detailX, detailY + 94, 150,
				new String[]{"Переводить", "Не переводить"}, new String[]{"TRANSLATE", "KEEP"},
				() -> keepValue ? "KEEP" : "TRANSLATE", v -> keepValue = "KEEP".equals(v));
		addRenderableWidget(keepChoice);
		notes = new EditBox(font, detailX, detailY + 134, detailW, 16, Component.empty());
		notes.setMaxLength(300);
		notes.setHint(Component.literal("Заметка (необязательно)"));
		addRenderableWidget(notes);

		saveBtn = new ActionButton(detailX, detailY + 180, 82, 18, "Сохранить", this::save);
		deleteBtn = new ActionButton(detailX + 88, detailY + 180, 76, 18, "Удалить", this::delete);
		addRenderableWidget(saveBtn);
		addRenderableWidget(deleteBtn);

		backBtn = new ActionButton(panelX + 12, panelY + panelH - 24, 82, 18, "Назад", () -> {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) mc.setScreenAndShow(new ConfigScreen(client, 3));
		});
		newBtn = new ActionButton(panelX + 100, panelY + panelH - 24, 92, 18, "Новый термин", () -> startNew());
		addRenderableWidget(backBtn);
		addRenderableWidget(newBtn);
		rebuildList();
	}

	private TermView findTerm(String en) {
		if (en == null) return null;
		String key = en.toLowerCase(Locale.ROOT);
		for (TermView t : allTerms()) if (t.key().equals(key)) return t;
		return null;
	}

	private List<TermView> allTerms() {
		List<TermView> out = new ArrayList<>();
		for (GlossaryTerm g : client.base().glossary) {
			if (g == null || g.termEn() == null || g.termEn().isBlank()) continue;
			boolean user = client.store().userGlossaryGet(g.termEn()) != null || "USER".equalsIgnoreCase(g.status());
			out.add(new TermView(g.termEn(), g.termRu() == null ? "" : g.termRu(), g.keep(), g.notes() == null ? "" : g.notes(), user));
		}
		out.sort(Comparator.comparing(t -> t.en().toLowerCase(Locale.ROOT)));
		return out;
	}

	private void rebuildList() {
		for (CacheRow r : rows) removeWidget(r);
		rows.clear();
		view.clear();
		String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
		for (TermView t : allTerms()) {
			if ("USER".equals(filter) && !t.user()) continue;
			if (!q.isEmpty() && !t.en().toLowerCase(Locale.ROOT).contains(q) && !t.ru().toLowerCase(Locale.ROOT).contains(q) && !t.notes().toLowerCase(Locale.ROOT).contains(q)) continue;
			view.add(t);
		}
		int pages = Math.max(1, (view.size() + PAGE_SIZE - 1) / PAGE_SIZE);
		page = Math.max(0, Math.min(page, pages - 1));
		int start = page * PAGE_SIZE;
		int end = Math.min(view.size(), start + PAGE_SIZE);
		for (int i = start; i < end; i++) {
			final TermView t = view.get(i);
			CacheRow row = new CacheRow(listX, listY + (i - start) * ROW_H, listW, t.en(), t.keep() ? "не переводить" : t.ru(), t.user(), t.user() ? "польз." : "база",
					() -> !newMode && t.key().equals(selectedKey),
					() -> select(t));
			rows.add(row);
			addRenderableWidget(row);
		}
		applyVisibility();
	}

	private void applyVisibility() {
		boolean has = newMode || selectedKey != null;
		termEn.visible = has;
		termRu.visible = has;
		keepChoice.visible = has;
		notes.visible = has;
		saveBtn.visible = has;
		deleteBtn.visible = has;
		termEn.setEditable(newMode);
		keepChoice.active = has;
		if (has) {
			if (!newMode) {
				TermView t = findTerm(selectedKey);
				if (t != null) {
					if (!termEn.getValue().equals(t.en())) setFieldFromStart(termEn, t.en());
					if (!termRu.getValue().equals(t.ru())) setFieldFromStart(termRu, t.keep() && t.ru().isBlank() ? "" : t.ru());
					if (notes.getValue() == null || !notes.getValue().equals(t.notes())) setFieldFromStart(notes, t.notes());
					keepValue = t.keep();
					deleteBtn.active = t.user();
				}
			} else {
				termEn.setEditable(true);
				keepValue = false;
				deleteBtn.active = false;
			}
			saveBtn.active = true;
		} else {
			saveBtn.active = false;
			deleteBtn.active = false;
		}
	}

	private void select(TermView t) {
		newMode = false;
		selectedKey = t.key();
		setFieldFromStart(termEn, t.en());
		setFieldFromStart(termRu, t.ru());
		setFieldFromStart(notes, t.notes());
		keepValue = t.keep();
		applyVisibility();
	}

	private void startNew() {
		newMode = true;
		selectedKey = null;
		setFieldFromStart(termEn, "");
		setFieldFromStart(termRu, "");
		setFieldFromStart(notes, "");
		keepValue = false;
		applyVisibility();
	}

	/** Заполнить поле так, чтобы курсор и прокрутка стояли в начале, а не в конце текста. */
	private static void setFieldFromStart(EditBox box, String value) {
		box.setValue(value == null ? "" : value);
		box.moveCursorToStart(false);
		box.setHighlightPos(0);
	}

	private void setStatus(String s) {
		status = s == null ? "" : s;
		statusUntil = System.currentTimeMillis() + 7000L;
	}

	private void save() {
		String en = termEn.getValue() == null ? "" : termEn.getValue().trim();
		String ru = termRu.getValue() == null ? "" : termRu.getValue().trim();
		String nt = notes.getValue() == null ? "" : notes.getValue().trim();
		if (en.isEmpty()) { setStatus("Укажите английский термин."); return; }
		if (!keepValue && ru.isEmpty()) { setStatus("Для перевода нужен русский текст (или выберите «Не переводить»)."); return; }
		if (client.store().putUserGlossary(new UserGlossaryTerm(en, ru, keepValue, nt))) {
			try { client.reloadBase(); } catch (Exception e) { setStatus("Термин сохранён, но база не перезагрузилась: " + e.getMessage()); return; }
			newMode = false;
			selectedKey = en.toLowerCase(Locale.ROOT);
			query = "";
			setFieldFromStart(search, "");
			filter = "ALL";
			// Перейти на страницу с сохранённым термином.
			List<TermView> all = allTerms();
			int idx = 0;
			for (int i = 0; i < all.size(); i++) if (all.get(i).key().equals(selectedKey)) { idx = i; break; }
			page = idx / PAGE_SIZE;
			rebuildList();
			TermView t = findTerm(en);
			if (t != null) select(t);
			setStatus("Сохранено. Старые автоматические переводы не переписаны — при необходимости очистите кэш.");
		} else {
			setStatus("Не удалось сохранить термин.");
		}
	}

	private void delete() {
		TermView t = findTerm(selectedKey);
		if (t == null || !t.user()) { setStatus("Это базовый термин — его нельзя удалить, можно только перекрыть переводом."); return; }
		if (client.store().deleteUserGlossary(t.en())) {
			try { client.reloadBase(); } catch (Exception ignored) { }
			TermView base = findTerm(t.en());
			if (base != null) select(base);
			else {
				selectedKey = null;
				newMode = false;
				setFieldFromStart(termEn, "");
				setFieldFromStart(termRu, "");
				setFieldFromStart(notes, "");
			}
			rebuildList();
			setStatus(base != null ? "Пользовательский термин удалён; снова действует базовый." : "Пользовательский термин удалён.");
		} else {
			setStatus("Не удалось удалить термин.");
		}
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
		g.text(font, "Редактор глоссария", panelX + 14, panelY + 8, Theme.TEXT, true);
		g.text(font, "база + пользовательский слой", panelX + 14 + font.width("Редактор глоссария") + 10, panelY + 9, Theme.TEXT_MUTED, false);
		int pages = Math.max(1, (view.size() + PAGE_SIZE - 1) / PAGE_SIZE);
		String pg = (page + 1) + " / " + pages;
		int pgW = font.width(pg);
		int mid = panelX + panelW - 63;
		g.text(font, pg, mid - pgW / 2, panelY + 40, Theme.TEXT_DIM, false);
		g.fill(listX - 4, listY - 4, listX + listW + 4, listY + PAGE_SIZE * ROW_H + 4, 0xFF101216);
		g.fill(listX - 4, listY - 4, listX + listW + 4, listY - 3, Theme.BORDER);
		if (view.isEmpty()) {
			g.text(font, "Ничего не найдено", listX + 12, listY + 14, Theme.TEXT_MUTED, false);
			g.text(font, "Измените поиск или фильтр.", listX + 12, listY + 28, Theme.TEXT_MUTED, false);
		}
		g.fill(detailX - 8, listY - 4, detailX - 7, listY + PAGE_SIZE * ROW_H + 4, Theme.BORDER);
		boolean has = newMode || selectedKey != null;
		if (!has) {
			g.text(font, "Выберите термин слева или нажмите «Новый термин».", detailX, detailY + 16, Theme.TEXT_MUTED, false);
			g.text(font, "Правка базы создаёт перекрытие; файлы базы не меняются.", detailX, detailY + 30, Theme.TEXT_MUTED, false);
		} else {
			g.text(font, "Английский термин" + (newMode ? " — новый" : ""), detailX, detailY, Theme.ACCENT, true);
			g.text(font, "Русский перевод", detailX, detailY + 40, Theme.ACCENT, true);
			g.text(font, "Режим", detailX, detailY + 80, Theme.ACCENT, true);
			g.text(font, "Заметка", detailX, detailY + 120, Theme.ACCENT, true);
			g.text(font, "Пользовательские правки перекрывают базу.", detailX, detailY + 212, Theme.TEXT_MUTED, false);
			g.text(font, "Старые автоматические переводы не переписываются.", detailX, detailY + 224, Theme.TEXT_MUTED, false);
			g.text(font, "«Не переводить» — оставить термин как есть.", detailX, detailY + 236, Theme.TEXT_MUTED, false);
		}
		if (!status.isBlank() && System.currentTimeMillis() < statusUntil) {
			String st = status;
			int maxW = panelX + panelW - 10 - (panelX + 204);
			while (st.length() > 4 && font.width(st + "…") > maxW) st = st.substring(0, st.length() - 1);
			if (!st.equals(status)) st = st + "…";
			g.text(font, st, panelX + 204, panelY + panelH - 19, Theme.WARN, false);
		}
		g.fill(panelX, panelY + panelH - 28, panelX + panelW, panelY + panelH - 27, Theme.BORDER);
		g.text(font, "Esc — назад", panelX + panelW - 96, panelY + panelH - 18, Theme.TEXT_MUTED, false);
		super.extractRenderState(g, mouseX, mouseY, delta);
	}

	@Override
	public boolean isPauseScreen() { return false; }

	@Override
	public void onClose() {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) mc.setScreenAndShow(new ConfigScreen(client, 3));
	}
}
