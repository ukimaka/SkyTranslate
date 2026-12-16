package ru.skytranslate.mc;

import net.minecraft.network.chat.Component;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.text.TextNormalizer;
import ru.skytranslate.core.service.TranslationService;

/** Общий помощник для mixin'ов: перевод Component на поверхностях без блокировки рендера. */
public final class MixinTranslate {
	private MixinTranslate() {}

	public static boolean surfaceEnabled(SkyTranslateClient c, TranslationKind kind) {
		var s = c.config().surfaces;
		return switch (kind) {
			case MENU_TITLE -> s.menus;
			case SIDEBAR -> s.sidebar;
			case TAB -> s.tab;
			case ACTION_BAR -> s.actionBar;
			case TITLE -> s.titles;
			case BOSS_BAR -> s.bossBar;
			case NPC_NAME, MOB_NAME -> s.entityNames;
			case SIGN -> s.signs;
			default -> true;
		};
	}

	/** Вернуть переведённый Component или оригинал (pending/ошибка/Alt). */
	public static Component translate(Component original, TranslationKind kind) {
		if (original == null) return null;
		try {
			SkyTranslateClient c = SkyTranslateClient.instance();
			if (c == null || !c.ready() || !c.active() || c.config() == null || !c.config().enabled) return original;
			if (!surfaceEnabled(c, kind)) return original;
			if (c.config().showOriginalOnAlt && AltState.down()) return original;
			String plain = original.getString();
			if (plain == null || plain.isBlank()) return original;
			if (kind == TranslationKind.SIDEBAR && isPureDateOrTime(plain)) return original;
			TranslationService.Result r = c.service().translate(kind, plain);
			if (r == null || r.pending() || !r.translated() || r.text() == null || r.text().isBlank()) return original;
			if (r.text().equals(plain)) return original;
			return ComponentTranslator.rebuild(original, r.text(), false, null);
		} catch (Throwable t) {
			return original;
		}
	}

	/** Даты/время/чисто числовые строки на sidebar не отправляем в LLM. */
	private static boolean isPureDateOrTime(String plain) {
		String s = TextNormalizer.clean(plain);
		if (s.isEmpty()) return true;
		if (s.matches("^\\d{1,2}:\\d{2}\\s*(?:am|pm)?$")) return true;
		if (s.matches("^\\d{1,2}/\\d{1,2}/\\d{2,4}.*$")) return true;
		int letters = 0;
		for (int i = 0; i < s.length(); i++) if (Character.isLetter(s.charAt(i))) letters++;
		return letters < 2;
	}
}
