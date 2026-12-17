package ru.skytranslate.mc.ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.skytranslate.mc.SkyTranslateClient;

import java.util.List;

/** Модальное подтверждение в стиле тёмного окна Skyblocker. Esc = «Нет». */
public final class ConfirmDialog extends Screen {
	private final SkyTranslateClient client;
	private final String message;
	private final Runnable onYes;
	private final Runnable onNo;
	private final String yesLabel;
	private final String noLabel;

	private int px, py, pw, ph;
	private List<net.minecraft.util.FormattedCharSequence> lines = List.of();

	public ConfirmDialog(SkyTranslateClient client, String message, Runnable onYes, Runnable onNo) {
		this(client, "Подтверждение", message, "Да", "Нет", onYes, onNo);
	}

	public ConfirmDialog(SkyTranslateClient client, String title, String message, String yesLabel, String noLabel, Runnable onYes, Runnable onNo) {
		super(Component.literal(title == null || title.isBlank() ? "Подтверждение" : title));
		this.client = client;
		this.message = message == null ? "" : message;
		this.yesLabel = yesLabel == null ? "Да" : yesLabel;
		this.noLabel = noLabel == null ? "Нет" : noLabel;
		this.onYes = onYes;
		this.onNo = onNo;
	}

	private void computeLayout() {
		pw = Math.min(400, width - 40);
		lines = font.split(Component.literal(message), pw - 36);
		ph = Math.max(116, 38 + lines.size() * 10 + 14 + 20 + 14);
		px = (width - pw) / 2;
		py = (height - ph) / 2;
	}

	@Override
	protected void init() {
		computeLayout();
		int bw = 92;
		int by = py + ph - 32;
		addRenderableWidget(new ActionButton(px + pw - 18 - bw * 2 - 8, by, bw, 20, yesLabel, () -> {
			Runnable r = onYes;
			if (r != null) r.run();
			else if (minecraft != null) minecraft.setScreenAndShow(null);
		}, 0xFF3B7D46, 0xFFFFFFFF));
		addRenderableWidget(new ActionButton(px + pw - 18 - bw, by, bw, 20, noLabel, this::cancel, Theme.BUTTON_BG, Theme.TEXT));
	}

	private void cancel() {
		Runnable r = onNo;
		// Сначала возвращаемся/закрываем, потом вызываем продолжение (оно откроет нужный экран).
		if (r != null) r.run();
		else if (minecraft != null) minecraft.setScreenAndShow(null);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.fill(0, 0, width, height, 0xA8000000);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		computeLayout();
		g.fill(px + 2, py + 3, px + pw + 2, py + ph + 3, 0x90000000);
		g.fill(px, py, px + pw, py + ph, Theme.PANEL);
		g.fill(px, py, px + pw, py + 1, Theme.BORDER);
		g.fill(px, py + ph - 1, px + pw, py + ph, Theme.BORDER);
		g.fill(px, py, px + 1, py + ph, Theme.BORDER);
		g.fill(px + pw - 1, py, px + pw, py + ph, Theme.BORDER);
		String t = getTitle().getString();
		int tw = font.width(t);
		g.text(font, t, px + (pw - tw) / 2, py + 11, Theme.TITLE_TEXT, false);
		g.fill(px + 14, py + 26, px + pw - 14, py + 27, Theme.CARD_DIVIDER);
		int y = py + 36;
		for (var line : lines) {
			g.text(font, line, px + 18, y, Theme.DESC_TEXT, false);
			y += 10;
		}
		super.extractRenderState(g, mouseX, mouseY, delta);
	}

	@Override
	public boolean isPauseScreen() { return false; }

	@Override
	public void onClose() {
		cancel();
	}
}
