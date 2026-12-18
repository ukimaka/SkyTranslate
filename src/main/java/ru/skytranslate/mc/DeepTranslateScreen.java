package ru.skytranslate.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.skytranslate.core.cache.StoredTranslation;
import ru.skytranslate.core.llm.LlmClient;
import ru.skytranslate.core.prompt.DeepPrompt;
import ru.skytranslate.core.text.TextNormalizer;
import ru.skytranslate.core.wiki.WikiClient;
import ru.skytranslate.mc.ui.ActionButton;
import ru.skytranslate.mc.ui.Theme;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Deep translate (H): принудительный глубокий перевод наведённого предмета через LLM
 * с контекстом вики, разбором терминов и пояснением. База и ручные правки не изменяются.
 */
public final class DeepTranslateScreen extends Screen {
	private final SkyTranslateClient client;
	private final HoverCapture.Capture capture;
	private boolean started = false;
	private boolean force = false;
	private volatile boolean cachedHit = false;
	private volatile boolean loading = true;
	private volatile String result = "";
	private volatile String error = "";
	private volatile List<String> sources = List.of();
	private volatile String status = "Готовлю запрос…";
	private String note = "";
	private int scroll = 0;
	private int panelX, panelY, panelW, panelH;
	private int contentX, contentY, contentW, contentH;
	private ActionButton retryBtn, closeBtn;
	private List<net.minecraft.util.FormattedCharSequence> lines = new ArrayList<>();

	public DeepTranslateScreen(SkyTranslateClient client, HoverCapture.Capture capture) {
		super(Component.literal("Глубокий перевод"));
		this.client = client;
		this.capture = capture;
	}

	@Override
	protected void init() {
		panelW = Math.min(width - 16, 720);
		panelH = Math.min(height - 16, 430);
		panelX = (width - panelW) / 2;
		panelY = (height - panelH) / 2;
		contentX = panelX + 14;
		contentY = panelY + 56;
		contentW = panelW - 28;
		contentH = panelH - 100;
		closeBtn = new ActionButton(contentX, panelY + panelH - 28, 86, 18, "Закрыть", this::close);
		retryBtn = new ActionButton(contentX + 94, panelY + panelH - 28, 92, 18, "Повторить", this::retry);
		addRenderableWidget(closeBtn);
		addRenderableWidget(retryBtn);
		if (!started) start();
		else rebuildLines();
	}

	private void close() {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) mc.setScreenAndShow(null);
	}

	private void retry() {
		if (loading) return;
		force = true;
		cachedHit = false;
		started = false;
		result = "";
		error = "";
		note = "";
		sources = List.of();
		scroll = 0;
		lines = new ArrayList<>();
		start();
	}

	/** Ключ кэша глубокого перевода: одна и та же пара name+lore не оплачивается повторно. */
	private static String deepKey(HoverCapture.Capture cap) {
		String src = deepSource(cap);
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			byte[] d = md.digest(src.getBytes(StandardCharsets.UTF_8));
			return "deep:v2:" + HexFormat.of().formatHex(d, 0, 16);
		} catch (Exception e) {
			return "deep:v2:" + Integer.toHexString(src.hashCode());
		}
	}

	private static String deepSource(HoverCapture.Capture cap) {
		StringBuilder b = new StringBuilder(cap.chat() ? "chat\n" : "item\n");
		b.append(cap.name() == null ? "" : cap.name());
		if (cap.lore() != null) for (String l : cap.lore()) b.append('\n').append(l == null ? "" : l);
		return b.toString();
	}

	private void start() {
		started = true;
		loading = true;
		status = "Ищу в вики и перевожу…";
		String name = capture.name();
		List<String> lore = capture.lore();
		boolean isChat = capture.chat();
		Thread t = new Thread(() -> {
			String cacheKey = deepKey(capture);
			String cacheSource = deepSource(capture);
			// Повторный H по тому же предмету/строке: отдаём сохранённый глубокий разбор без запроса к LLM и вики.
			if (!force) {
				try {
					StoredTranslation cached = client.store().get(cacheKey);
					if (cached != null && !cached.isUser() && cached.translation() != null && !cached.translation().isBlank()) {
						result = cached.translation();
						status = "Из кэша (0 токенов)";
						error = "";
						cachedHit = true;
						loading = false;
						finish(List.of(), "");
						return;
					}
				} catch (Throwable ignored) { }
			}
			String wikiCtx = "";
			List<String> src = List.of();
			try {
				WikiClient wiki = client.wiki();
				if (wiki != null && wiki.enabled()) {
					WikiClient.WikiResult wr = wiki.contextFor(name);
					wikiCtx = wr.context() == null ? "" : wr.context();
					src = wr.sources() == null ? List.of() : wr.sources();
				}
			} catch (Throwable ignored) { }
			if (!client.service().llmUsable()) {
				error = "Нейросеть недоступна: " + (client.config().llmEnabled ? "проверьте ключ, лимиты и безопасный режим в настройках." : "нейросетевой перевод выключен.");
				status = "Не удалось выполнить";
				loading = false;
				finish(src, "");
				return;
			}
			LlmClient.CompletionResult cr;
			try {
				StringBuilder srcAll = new StringBuilder(name == null ? "" : name).append('\n');
				if (lore != null) for (String l : lore) srcAll.append(l == null ? "" : l).append('\n');
				var hints = client.base() == null ? java.util.List.<ru.skytranslate.core.text.TermHint>of() : client.base().findTermHints(srcAll.toString());
				String acceptedName = null;
				if (!isChat && name != null && !name.isBlank()) {
					try {
						var old = client.service().existingTranslation(ru.skytranslate.core.service.TranslationKind.ITEM_NAME, name);
						if (old != null && old.translated() && old.text() != null && !old.text().isBlank()
								&& !old.text().equalsIgnoreCase(name) && old.text().codePoints().anyMatch(cp -> cp >= 0x0400 && cp <= 0x04FF)) {
							acceptedName = old.text();
						}
					} catch (Throwable ignored) { }
				}
				String userPrompt = isChat ? DeepPrompt.userChat(name, wikiCtx, hints) : DeepPrompt.user(name, lore, wikiCtx, hints, acceptedName);
				cr = client.service().llm().complete(DeepPrompt.system(), userPrompt, 1100);
				// Название в первой строке ПЕРЕВОДА должно совпасть с уже принятым переводом тултипа;
				// если модель всё равно написала другой вариант — один раз повторяем с жёстким напоминанием.
				if (cr.ok() && !isChat && acceptedName != null && !DeepPrompt.acceptedNameUsed(cr.text(), acceptedName)) {
					try {
						String strict = userPrompt + "\n\nВАЖНО: в предыдущем ответе первая строка ПЕРЕВОДА не совпала с принятым названием. Напиши в первой строке ПЕРЕВОДА дословно «" + acceptedName + "» и используй только этот вариант в тексте и в ТЕРМИНАХ.";
						LlmClient.CompletionResult again = client.service().llm().complete(DeepPrompt.system(), strict, 1100);
						if (again != null) {
							client.store().addUsage(1, again.promptTokens(), again.completionTokens());
							if (again.ok()) cr = again;
						}
					} catch (Throwable ignored) { }
				}
			} catch (Throwable e) {
				cr = new LlmClient.CompletionResult(false, "", 0, 0, "Ошибка: " + e.getMessage(), 0);
			}
			if (cr.ok()) {
				client.store().addUsage(1, cr.promptTokens(), cr.completionTokens());
				result = cr.text();
				// Кэшируем именно глубокий разбор в отдельном пространстве ключей "deep|...",
				// чтобы он не подменял обычные auto-переводы тултипов/чата.
				try {
					client.store().putLlm(cacheKey, "deep", cacheSource, TextNormalizer.normalizeKey(cacheSource),
							result, isChat ? "chat" : "item", client.service().llm().model(), "deep");
				} catch (Throwable ignored) { }
				cachedHit = false;
				status = "Готово" + (wikiCtx.isBlank() ? " (без вики)" : " (с контекстом вики)");
				error = "";
			} else {
				error = cr.error() == null || cr.error().isBlank() ? "Не удалось получить ответ нейросети" : cr.error();
				status = "Ошибка";
			}
			loading = false;
			finish(src, wikiCtx);
		}, "SkyTranslate-deep");
		t.setDaemon(true);
		t.start();
	}

	private void finish(List<String> src, String wikiCtx) {
		sources = src;
		note = cachedHit ? "Из кэша — повторный запрос не потребовался"
				: (wikiCtx != null && !wikiCtx.isBlank() ? "Вики: " + src.size() + " источник(ов)" : "Вики не использовалась");
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) mc.execute(() -> { if (mc.gui.screen() == this) rebuildLines(); });
	}

	private void rebuildLines() {
		List<net.minecraft.util.FormattedCharSequence> out = new ArrayList<>();
		String text;
		if (loading) text = status;
		else if (error != null && !error.isBlank() && (result == null || result.isBlank())) text = error;
		else text = result == null ? "" : result;
		for (var l : font.split(Component.literal(text), contentW - 10)) out.add(l);
		if (!loading && sources != null && !sources.isEmpty()) {
			out.addAll(font.split(Component.literal(""), contentW));
			out.addAll(font.split(Component.literal("Источники вики:"), contentW));
			for (String s : sources) out.addAll(font.split(Component.literal("• " + s), contentW - 8));
		}
		if (!loading && (error != null && !error.isBlank()) && result != null && !result.isBlank()) {
			out.addAll(font.split(Component.literal(""), contentW));
			out.addAll(font.split(Component.literal("Примечание: " + error), contentW));
		}
		lines = out;
		int visible = Math.max(1, contentH / 11);
		scroll = Math.max(0, Math.min(scroll, Math.max(0, lines.size() - visible)));
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.fill(0, 0, width, height, 0xC0000000);
		g.fillGradient(0, 0, width, height, 0xA0101218, 0xD0080A0E);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.fill(panelX, panelY, panelX + panelW, panelY + panelH, Theme.PANEL);
		g.fill(panelX, panelY, panelX + panelW, panelY + 26, Theme.TITLE_BAR);
		g.fill(panelX, panelY, panelX + panelW, panelY + 1, Theme.ACCENT);
		g.fill(panelX, panelY + panelH - 1, panelX + panelW, panelY + panelH, Theme.BORDER);
		g.fill(panelX, panelY, panelX + 1, panelY + panelH, Theme.BORDER);
		g.fill(panelX + panelW - 1, panelY, panelX + panelW, panelY + panelH, Theme.BORDER);
		g.text(font, "Глубокий перевод", panelX + 14, panelY + 8, Theme.TEXT, true);
		g.text(font, status == null ? "" : status, panelX + 14 + font.width("Глубокий перевод") + 10, panelY + 9, Theme.TEXT_DIM, false);
		g.text(font, (capture.chat() ? "Строка чата: " : "Оригинал: ") + trim(capture.name(), contentW - 130), contentX, panelY + 34, Theme.ACCENT, true);
		if (loading) {
			g.text(font, "Обычно занимает 5–15 секунд. Закрыть можно в любой момент.", contentX, contentY + 4, Theme.TEXT_MUTED, false);
		}
		int visible = Math.max(1, contentH / 11);
		int y = contentY;
		for (int i = scroll; i < lines.size() && i < scroll + visible; i++) {
			g.text(font, lines.get(i), contentX, y, Theme.TEXT, false);
			y += 11;
		}
		if (lines.size() > visible) {
			int trackX = panelX + panelW - 12;
			g.fill(trackX, contentY, trackX + 4, contentY + contentH, 0xFF15171C);
			int knobH = Math.max(16, contentH * visible / lines.size());
			int maxScroll = Math.max(1, lines.size() - visible);
			int knobY = contentY + (contentH - knobH) * scroll / maxScroll;
			g.fill(trackX, knobY, trackX + 4, knobY + knobH, Theme.ACCENT_DARK);
			g.text(font, "колесо — прокрутка", panelX + panelW - 112, panelY + panelH - 22, Theme.TEXT_MUTED, false);
		}
		if (note != null && !note.isBlank()) {
			g.text(font, note, contentX + 200, panelY + panelH - 22, Theme.TEXT_MUTED, false);
		}
		super.extractRenderState(g, mouseX, mouseY, delta);
	}

	private static String trim(String s, int maxW) {
		if (s == null) return "";
		if (s.length() <= Math.max(8, maxW / 6)) return s;
		return s.substring(0, Math.max(8, maxW / 6)) + "…";
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (mouseX >= contentX && mouseX <= contentX + contentW && mouseY >= contentY && mouseY <= contentY + contentH) {
			int visible = Math.max(1, contentH / 11);
			int max = Math.max(0, lines.size() - visible);
			scroll = Math.max(0, Math.min(max, scroll - (int) Math.round(scrollY * 3)));
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean isPauseScreen() { return false; }

	@Override
	public void onClose() { close(); }
}
