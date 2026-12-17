package ru.skytranslate.mc;

import net.minecraft.network.chat.Component;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.text.TextNormalizer;
import ru.skytranslate.core.service.TranslationService;

/** Общий помощник для mixin'ов: перевод Component на поверхностях без блокировки рендера. */
public final class MixinTranslate {
	private MixinTranslate() {}

	/**
	 * Старые отдельные переключатели поверхностей удалены из интерфейса: решение «переводить или нет»
	 * принимает TranslationService.groupEnabled() по дереву групп. Исключение — Alt (ниже).
	 */
	public static boolean surfaceEnabled(SkyTranslateClient c, TranslationKind kind) {
		return true;
	}

	/** Вернуть переведённый Component или оригинал (pending/ошибка/Alt). */
	public static Component translate(Component original, TranslationKind kind) {
		if (original == null) return null;
		try {
			SkyTranslateClient c = SkyTranslateClient.instance();
			if (c == null || !c.ready() || !c.active() || c.config() == null || !c.config().enabled) return original;
			if (!surfaceEnabled(c, kind)) return original;
			if (AltState.down()) return original;
			String plain = original.getString();
			if (plain == null || plain.isBlank()) return original;
			// Названия локаций на scoreboard / action bar / крупных надписях идут через группу
			// «Названия локаций»: при выключенной группе остаются оригинальными (даже в scoreboard).
			if (kind == TranslationKind.SIDEBAR || kind == TranslationKind.ACTION_BAR || kind == TranslationKind.TITLE) {
				try {
					if (c.service().base() != null && c.service().base().isLocationLine(plain)) kind = TranslationKind.LOCATION;
				} catch (Throwable ignored) { }
			}
			if (kind == TranslationKind.SIDEBAR && isPureDateOrTime(plain)) return original;
			if (kind == TranslationKind.TAB) return TabTranslator.translate(c, original);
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
