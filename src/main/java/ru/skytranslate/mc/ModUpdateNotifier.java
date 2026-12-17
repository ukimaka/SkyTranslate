package ru.skytranslate.mc;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.update.ModReleaseChecker;

import java.net.URI;

/**
 * Предупреждение о новой версии мода в чате при каждом входе на Hypixel.
 * Ничего не скачивает и не устанавливает: только сообщение со ссылкой на релиз GitHub.
 */
public final class ModUpdateNotifier {
	private ModUpdateNotifier() {}

	public static void register(SkyTranslateClient client) {
		ClientPlayConnectionEvents.JOIN.register((handler, sender, mc) -> {
			try {
				ServerData sd = handler == null ? null : handler.getServerData();
				if (!SkyTranslateClient.isHypixelServer(sd)) return;
				if (client == null || client.config() == null || client.service() == null) return;
				String current = SkyTranslateMod.VERSION;
				var cfg = client.config();
				Thread t = new Thread(() -> {
					try {
						ModReleaseChecker.Result r = new ModReleaseChecker().check(cfg, current);
						if (!r.updateAvailable() || r.latestVersion() == null || r.latestVersion().isBlank()) return;
						Minecraft m = Minecraft.getInstance();
						if (m == null) return;
						m.execute(() -> {
							try {
								if (m.getConnection() == null) return;
								Component msg = Component.literal("§6[SkyTranslate] §fВышло обновление мода: §e" + r.latestVersion()
										+ "§f (установлена §7" + current + "§f). Скачать: §b" + r.releaseUrl())
										.withStyle(Style.EMPTY.withClickEvent(new ClickEvent.OpenUrl(URI.create(r.releaseUrl()))));
								if (m.gui != null && m.gui.hud != null) {
									ChatComponent chat = m.gui.hud.getChat();
									if (chat != null) chat.addClientSystemMessage(msg);
								}
								SkyTranslateMod.LOGGER.info("Mod update available: {} -> {} ({})", current, r.latestVersion(), r.releaseUrl());
							} catch (Throwable t2) {
								SkyTranslateMod.LOGGER.warn("Mod update chat message failed: {}", t2.toString());
							}
						});
					} catch (Throwable ignored) { }
				}, "SkyTranslate-mod-update");
				t.setDaemon(true);
				t.start();
			} catch (Throwable t) {
				SkyTranslateMod.LOGGER.warn("Mod update join hook failed: {}", t.toString());
			}
		});
	}
}
