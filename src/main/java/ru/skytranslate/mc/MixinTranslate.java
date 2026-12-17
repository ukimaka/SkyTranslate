package ru.skytranslate.mc;

import net.minecraft.network.chat.Component;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.text.TextNormalizer;
import ru.skytranslate.core.service.TranslationService;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
			// Сезон и день SkyBlock в scoreboard/action bar («Early Autumn 7th») переводим детерминированно
			// из базы игры: не зависим от нейросети, не ломаем окончания и не тратим токены.
			if (kind == TranslationKind.SIDEBAR || kind == TranslationKind.ACTION_BAR || kind == TranslationKind.TITLE) {
				String sd = seasonDayRu(plain);
				if (sd != null) {
					Component rebuilt = ComponentTranslator.rebuild(original, sd, false, null);
					if (rebuilt != null) return rebuilt;
				}
			}
			if (kind == TranslationKind.TAB) return TabTranslator.translate(c, original);
			TranslationService.Result r = c.service().translate(kind, plain);
			if (r == null || r.pending() || !r.translated() || r.text() == null || r.text().isBlank()) return original;
			if (r.text().equals(plain)) return original;
			return ComponentTranslator.rebuild(original, r.text(), false, null);
		} catch (Throwable t) {
			return original;
		}
	}

	private static final Pattern SEASON_DAY = Pattern.compile("^(Early|Late)\\s+(Spring|Summer|Autumn|Winter)\\s+(\\d{1,2})(?:st|nd|rd|th)$", Pattern.CASE_INSENSITIVE);

	/**
	 * «Early Autumn 7th» → «Ранняя осень, 7-й день». Возвращает null для остальных строк.
	 * Нужно до LLM: иначе маскер/модель коверкают порядковый суффикс («7th» → «7tч»).
	 */
	public static String seasonDayRu(String plain) {
		String s = TextNormalizer.clean(plain);
		if (s.isEmpty()) return null;
		Matcher m = SEASON_DAY.matcher(s);
		if (!m.matches()) return null;
		boolean early = m.group(1).toLowerCase(Locale.ROOT).equals("early");
		String key = m.group(2).toLowerCase(Locale.ROOT);
		String season = switch (key) {
			case "spring" -> "весна";
			case "summer" -> "лето";
			case "autumn" -> "осень";
			default -> "зима";
		};
		// Лето — средний род: «Раннее лето», «Позднее лето»; остальные сезоны — женский.
		String adj = key.equals("summer") ? (early ? "Раннее" : "Позднее") : (early ? "Ранняя" : "Поздняя");
		String day = m.group(3);
		return adj + " " + season + ", " + day + "-й день";
	}

	/**
	 * Даты/время/URL/чисто числовые строки на sidebar не отправляем в LLM и не пересобираем:
	 * так сохраняются исходные пробелы, иконки и цвета (Custom Scoreboard: «12/18/2026 m109dR»,
	 * «10:55am ☽», «www.hypixel.net»). Название сезона/события («Early Autumn 7h») сюда не попадает.
	 */
	public static boolean isPureDateOrTime(String plain) {
		String s = TextNormalizer.clean(plain);
		if (s.isEmpty()) return true;
		// Снимаем декоративные иконки/эмодзи по краям: «☽ 10:55am ☀» → «10:55am».
		String core = s.replaceAll("^[^\\p{L}\\p{N}]+", "").replaceAll("[^\\p{L}\\p{N}]+$", "").trim();
		if (core.isEmpty()) return true;
		if (core.matches("^\\d{1,2}:\\d{2}(?::\\d{2})?\\s*(?:am|pm)?$")) return true;
		// Дата + необязательный код лобби/профиля: «12/18/2026», «12/18/2026 m109dR».
		if (core.matches("^\\d{1,2}/\\d{1,2}/\\d{2,4}(?:\\s+[A-Za-z0-9]+)?$")) return true;
		if (core.matches("^\\d{4}-\\d{2}-\\d{2}(?:\\s+[A-Za-z0-9]+)?$")) return true;
		// Ссылки не переводим.
		if (s.matches("(?i)^(?:https?://|www\\.)\\S+$")) return true;
		int letters = 0;
		for (int i = 0; i < s.length(); i++) if (Character.isLetter(s.charAt(i))) letters++;
		return letters < 2;
	}
}
