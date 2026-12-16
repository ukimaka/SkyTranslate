package ru.skytranslate.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.TextAlignment;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix3x2f;

/**
 * Определяет текст строки чата под курсором в открытом ChatScreen.
 * Использует тот же механизм, что и ванильный клик по чату (ActiveTextCollector),
 * но записывает текст наведённой строки — для Alt+H (Deep translate в чате).
 */
public final class ChatHoverCapture {
	private ChatHoverCapture() {}

	public static String hoveredLine(Minecraft mc, double mouseX, double mouseY) {
		if (mc == null || mc.gui == null || mc.gui.hud == null) return null;
		try {
			ChatComponent chat = mc.gui.hud.getChat();
			if (chat == null) return null;
			int bottom = mc.getWindow().getGuiScaledHeight();
			int ticks = mc.gui.hud.getGuiTicks();
			Collector c = new Collector(mc.font, mouseX, mouseY);
			chat.captureClickableText(c, bottom, ticks, ChatComponent.DisplayMode.FOREGROUND);
			return c.found;
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static final class Collector implements ActiveTextCollector {
		final Font font;
		final double mouseX, mouseY;
		ActiveTextCollector.Parameters params;
		String found = null;

		Collector(Font font, double mouseX, double mouseY) {
			this.font = font;
			this.mouseX = mouseX;
			this.mouseY = mouseY;
		}

		@Override
		public ActiveTextCollector.Parameters defaultParameters() {
			return new ActiveTextCollector.Parameters(new Matrix3x2f().identity());
		}

		@Override
		public void defaultParameters(ActiveTextCollector.Parameters parameters) {
			this.params = parameters;
		}

		@Override
		public void accept(TextAlignment alignment, int x, int y, ActiveTextCollector.Parameters parameters, FormattedCharSequence text) {
			try {
				int left = alignment.calculateLeft(x, font, text);
				GuiTextRenderState state = new GuiTextRenderState(font, text, parameters.pose(), left, y,
						ARGB.white(parameters.opacity()), 0, true, true, parameters.scissor());
				ActiveTextCollector.findElementUnderCursor(state, (float) mouseX, (float) mouseY, style -> {
					if (found == null) found = textOf(text);
				});
			} catch (Throwable ignored) { }
		}

		@Override
		public void acceptScrolling(Component text, int x, int y, int width, int height, int offset, ActiveTextCollector.Parameters parameters) {
			// Чат рисуется через accept(), не через acceptScrolling().
		}

		private static String textOf(FormattedCharSequence seq) {
			StringBuilder b = new StringBuilder();
			seq.accept((index, style, codepoint) -> {
				b.appendCodePoint(codepoint);
				return true;
			});
			return b.toString().trim();
		}
	}
}
