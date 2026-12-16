package ru.skytranslate.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import ru.skytranslate.core.update.DataUpdater;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Клиентская команда /skytranslate: настройки, база, сборщик, обновления. */
public final class SkyTranslateCommand {
	private SkyTranslateCommand() {}

	public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, SkyTranslateClient client) {
		LiteralArgumentBuilder<FabricClientCommandSource> root = ClientCommands.literal("skytranslate")
				.executes(ctx -> { client.openConfig(); return 1; })
				.then(ClientCommands.literal("config").executes(ctx -> { client.openConfig(); return 1; }))
				.then(ClientCommands.literal("reload").executes(ctx -> {
					try {
						client.reloadBase();
						feedback(ctx.getSource(), "База перезагружена: " + client.base().dataVersion + " • предметов: " + client.base().itemsByName.size());
					} catch (Exception e) {
						feedback(ctx.getSource(), "Ошибка загрузки базы: " + e.getMessage());
					}
					return 1;
				}))
				.then(ClientCommands.literal("check").executes(ctx -> {
					feedback(ctx.getSource(), "База " + client.base().dataVersion + " • предметов: " + client.base().itemsByName.size()
							+ " • способностей: " + client.base().abilities.size() + " • статов: " + client.base().stats.size()
							+ " • глоссарий: " + client.base().glossary.size());
					feedback(ctx.getSource(), client.service().statusSummary());
					return 1;
				}))
				.then(ClientCommands.literal("missing").executes(ctx -> {
					feedback(ctx.getSource(), "Непереведённых строк: " + client.store().missingCount() + ". Экспорт: /skytranslate export");
					return 1;
				}))
				.then(ClientCommands.literal("export").executes(ctx -> {
					try {
						Path dir = client.gameDir().resolve("skytranslate").resolve("exports");
						Files.createDirectories(dir);
						Path file = dir.resolve("missing-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".csv");
						int n = client.store().exportMissing(file);
						feedback(ctx.getSource(), "Экспортировано строк: " + n + " → " + file);
					} catch (Exception e) {
						feedback(ctx.getSource(), "Ошибка экспорта: " + e.getMessage());
					}
					return 1;
				}))
				.then(ClientCommands.literal("cache")
						.then(ClientCommands.literal("clear").executes(ctx -> {
							int n = client.store().clearAuto();
							feedback(ctx.getSource(), "Удалено auto-переводов: " + n);
							return 1;
						}))
						.executes(ctx -> {
							feedback(ctx.getSource(), "Кэш: " + client.store().count() + " (auto " + client.store().countAuto() + ")");
							return 1;
						}))
				.then(ClientCommands.literal("update").executes(ctx -> {
					feedback(ctx.getSource(), "Проверяю data-релиз GitHub…");
					FabricClientCommandSource src = ctx.getSource();
					Thread t = new Thread(() -> {
						DataUpdater.Outcome o = client.checkUpdatesNow(true);
						Minecraft mc = Minecraft.getInstance();
						if (mc != null) mc.execute(() -> feedback(src, o.message()));
					}, "SkyTranslate-cmd-update");
					t.setDaemon(true);
					t.start();
					return 1;
				}));
		dispatcher.register(root);
	}

	private static void feedback(FabricClientCommandSource source, String text) {
		try {
			source.sendFeedback(Component.literal("[SkyTranslate] " + text));
		} catch (Throwable ignored) { }
	}
}
