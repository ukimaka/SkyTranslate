package ru.skytranslate.mc;

import com.mojang.blaze3d.platform.InputConstants;
import ru.skytranslate.core.config.Config;

/**
 * Состояние клавиши показа оригинала. По умолчанию — Alt (левая или правая);
 * клавишу можно переназначить или убрать в настройках («Основное → Клавиши»).
 */
public final class AltState {
	private AltState() {}

	public static boolean down() {
		try {
			int code = -1;
			SkyTranslateClient c = SkyTranslateClient.instance();
			Config cfg = c == null ? null : c.config();
			if (cfg != null && cfg.keys != null) code = cfg.keys.originalKey;
			if (code == -2) return false; // клавиша убрана
			if (code == -1 || code == 0) {
				return InputConstants.isKeyDown(InputConstants.KEY_LALT) || InputConstants.isKeyDown(InputConstants.KEY_RALT);
			}
			return InputConstants.isKeyDown(code);
		} catch (Throwable t) {
			return false;
		}
	}
}
