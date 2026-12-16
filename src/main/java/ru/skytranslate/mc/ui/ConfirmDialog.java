package ru.skytranslate.mc.ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.skytranslate.mc.SkyTranslateClient;

import java.util.List;

/** Модальное подтверждение в стиле тёмного окна. Esc = «Нет». */
public final class ConfirmDialog extends Screen {
	private final SkyTranslateClient client;
	private final String message;
	private final Runnable onYes;
	private final Runnable onNo;
	private final String yesLabel;
	private final String noLabel;

	public ConfirmDialog(SkyTranslateClient client, String message, Runnable onYes, Runnable onNo) {
		this(client, "Подтверждение", message, "Да", "Нет", onYes, onNo);
	}

	public ConfirmDialog(SkyTranslateClient client, String title, String message, String yesLabel, String noLabel, Runnable onYes, Runnable onNo) {
		super(Component.literal(title));
		this.client = client;
		this.message = message;
		this.yesLabel = yesLabel;
		this.noLabel = noLabel;
		this.onYes = onYes;
		this.onNo = onNo;
	}

	@Override
	protected void init() {
		int pw = Math.min(360, width - 40);
		int ph = 130;
		int px = (width - pw) / 2;
		int py = (height - ph) / 2;
		int bw = 90;
		addRenderableWidget(new ActionButton(px + pw / 2 - bw - 6, py + ph - 34, bw, 18, yesLabel, () -> {
			Runnable r = onYes;
			if (r != null) r.run();
		}, 0xFF2E7D32, 0xFFFFFFFF));
		addRenderableWidget(new ActionButton(px + pw / 2 + 6, py + ph - 34, bw, 18, noLabel, this::cancel, 0xFF2A2E38, Theme.TEXT));
	}

	private void cancel() {
		Runnable r = onNo;
		// Сначала возвращаемся/закрываем, потом вызываем продолжение (оно откроет нужный экран).
		if (r != null) r.run();
		else if (minecraft != null) minecraft.setScreenAndShow(null);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		g.fill(0, 0, width, height, Theme.BG_DIM);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		int pw = Math.min(360, width - 40);
		int ph = 130;
		int px = (width - pw) / 2;
		int py = (height - ph) / 2;
		g.fill(px, py, px + pw, py + ph, Theme.PANEL);
		g.fill(px, py, px + pw, py + 1, Theme.ACCENT);
		g.fill(px, py + ph - 1, px + pw, py + ph, Theme.BORDER);
		g.fill(px, py, px + 1, py + ph, Theme.BORDER);
		g.fill(px + pw - 1, py, px + pw, py + ph, Theme.BORDER);
		g.text(font, getTitle(), px + 14, py + 12, Theme.TEXT, true);
		List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(message), pw - 28);
		int y = py + 34;
		for (var line : lines) {
			g.text(font, line, px + 14, y, Theme.TEXT, false);
			y += 12;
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
