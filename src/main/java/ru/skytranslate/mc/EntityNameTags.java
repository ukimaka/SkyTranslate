package ru.skytranslate.mc;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import ru.skytranslate.core.service.TranslationKind;

/**
 * Имена сущностей: определение вида (ник игрока / NPC / моб) и страховочный перевод
 * на финальном этапе — перед отрисовкой имени.
 *
 * <p>Основной путь — хук {@code EntityRenderer.getNameTag}. Но в игре установлены другие моды
 * (Skyblocker, SkyHanni, SkyOcean, Skyblocker/Catharsis и т.п.), которые тоже меняют имя сущности
 * или аргумент {@code submitNameTag}; при конфликте порядка хуков перевод мог теряться (в частности,
 * у имён, видимых сквозь стену). Поэтому перед {@code submitNameDisplay} проверяем итоговый
 * {@code nameTag}/{@code scoreText}: если там всё ещё английский текст, переводим его тем же
 * сервисом. Уже переведённые строки (с кириллицей) не трогаем, ники реальных игроков — тоже.</p>
 */
public final class EntityNameTags {
	private EntityNameTags() {}

	/** Вид имени для группы перевода; null — настоящий игрок (ник не переводим). */
	public static TranslationKind kindFor(Entity entity) {
		if (entity == null) return null;
		if (entity instanceof Player player) {
			try {
				if (player.getUUID() != null && player.getUUID().version() == 4) return null;
			} catch (Throwable ignored) {
				return null;
			}
			return TranslationKind.NPC_NAME;
		}
		if (entity instanceof ArmorStand) return TranslationKind.NPC_NAME;
		return TranslationKind.MOB_NAME;
	}

	/**
	 * Нужен ли финальный страховочный перевод: в строке есть латиница и нет кириллицы.
	 * Даты/время/URL и уже русские строки пропускаем.
	 */
	public static boolean shouldTranslateFinal(String text) {
		if (text == null || text.isBlank()) return false;
		try {
			if (MixinTranslate.isPureDateOrTime(text)) return false;
		} catch (Throwable ignored) { }
		boolean latin = false, cyrillic = false;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) latin = true;
			else if ((c >= '\u0400' && c <= '\u04FF') || c == '\u0401' || c == '\u0451') cyrillic = true;
		}
		return latin && !cyrillic;
	}

	/** Страховочный перевод итоговых имён перед отрисовкой; ошибки не должны ломать рендер. */
	public static void translateState(Entity entity, EntityRenderState state) {
		if (entity == null || state == null) return;
		try {
			// Только живые сущности/игроки/голограммы; таблички и рамки не трогаем.
			if (!(entity instanceof LivingEntity)) return;
			TranslationKind kind = kindFor(entity);
			if (kind == null) return;
			Component nt = state.nameTag;
			if (nt != null && shouldTranslateFinal(nt.getString())) {
				Component tr = MixinTranslate.translate(nt, kind);
				if (tr != null) state.nameTag = tr;
			}
			Component st = state.scoreText;
			if (st != null && shouldTranslateFinal(st.getString())) {
				Component tr = MixinTranslate.translate(st, kind);
				if (tr != null) state.scoreText = tr;
			}
		} catch (Throwable ignored) { }
	}
}
