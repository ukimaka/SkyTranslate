package ru.skytranslate.mc.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;

/** Строка списка в редакторе кэша: оригинал + перевод, пометка ручной/LLM. */
public final class CacheRow extends AbstractWidget {
	private final String source;
	private final String translation;
	private final boolean user;
	private final String badge;
	private final BooleanSupplier selected;
	private final Runnable action;

	public CacheRow(int x, int y, int width, String source, String translation, boolean user, BooleanSupplier selected, Runnable action) {
		this(x, y, width, source, translation, user, user ? "ручн." : "нейросеть", selected, action);
	}

	public CacheRow(int x, int y, int width, String source, String translation, boolean user, String badge, BooleanSupplier selected, Runnable action) {
		super(x, y, width, 34, Component.empty());
		this.source = source == null ? "" : source;
		this.translation = translation == null ? "" : translation;
		this.user = user;
		this.badge = badge == null ? "" : badge;
		this.selected = selected;
		this.action = action;
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubled) {
		action.run();
	}

	@Override
	protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		Font font = Minecraft.getInstance().font;
		boolean sel = selected.getAsBoolean();
		boolean hover = isHovered();
		int x = getX(), y = getY();
		if (sel) {
			g.fill(x, y, x + width, y + height, 0xFF2A2F3E);
			g.fill(x, y, x + 2, y + height, Theme.ACCENT);
		} else if (hover) {
			g.fill(x, y, x + width, y + height, 0xFF20242D);
		}
		g.fill(x, y + height - 1, x + width, y + height, 0xFF20242D);
		int bw = font.width(this.badge);
		String src = trim(font, source.replace('\n', ' '), width - bw - 22);
		g.text(font, src, x + 8, y + 5, Theme.TEXT, false);
		g.text(font, this.badge, x + width - bw - 6, y + 5, user ? Theme.GREEN : Theme.TEXT_MUTED, false);
		String tr = trim(font, translation.replace('\n', ' '), width - 16);
		g.text(font, tr, x + 8, y + 18, Theme.TEXT_DIM, false);
	}

	private static String trim(Font font, String s, int maxW) {
		if (s == null) return "";
		if (font.width(s) <= maxW) return s;
		String t = s;
		while (t.length() > 2 && font.width(t + "…") > maxW) t = t.substring(0, t.length() - 1);
		return t + "…";
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput out) { }
}
