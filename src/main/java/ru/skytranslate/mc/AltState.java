package ru.skytranslate.mc;

import com.mojang.blaze3d.platform.InputConstants;

/** Состояние Alt для показа оригинала. */
public final class AltState {
	private AltState() {}

	public static boolean down() {
		try {
			return InputConstants.isKeyDown(InputConstants.KEY_LALT) || InputConstants.isKeyDown(InputConstants.KEY_RALT);
		} catch (Throwable t) {
			return false;
		}
	}
}
