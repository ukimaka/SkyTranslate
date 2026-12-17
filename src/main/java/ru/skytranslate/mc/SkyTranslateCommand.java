package ru.skytranslate.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import ru.skytranslate.core.update.DataUpdater;
import ru.skytranslate.core.validate.BaseValidator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Клиентская команда /skytranslate: настройки, база, сборщик, обновления. */
public final class SkyTranslateCommand {
	private SkyTranslateCommand() {}

	public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, SkyTranslateClient client) {
		LiteralArgumentBuilder<FabricClientCommandSource> root = ClientCommands.literal("skytranslate")
				.executes(ctx -> { client.requestOpenConfig(0); return 1; })
				.then(ClientCommands.literal("config").executes(ctx -> { client.requestOpenConfig(0); return 1; }))
				.then(ClientCommands.literal("help").executes(ctx -> {
					feedback(ctx.getSource(), "/skytranslate — открыть настройки; config — то же; reload — перечитать базу; check — сводка + отчёт проверки базы; report — только отчёт; dump — диагностический дамп; missing — счётчик непереведённого; export — экспорт CSV; cache — статистика кэша; cache clear — очистить автоматические переводы; update — проверить обновление базы; help — эта справка.");
					return 1;
				}))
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
							+ " • глоссарий: " + client.base().glossary.size() + " • ванильных названий: " + client.base().vanillaNames.size());
					feedback(ctx.getSource(), client.service().statusSummary());
					try {
						BaseValidator.Report r = BaseValidator.validate(client.base());
						Path file = client.configDir().resolve("check-report.txt");
						Files.writeString(file, r.text() + "\n", java.nio.charset.StandardCharsets.UTF_8);
						feedback(ctx.getSource(), "Проверка базы: " + r.summary() + " → " + file);
					} catch (Exception e) {
						feedback(ctx.getSource(), "Ошибка проверки базы: " + e.getMessage());
					}
					return 1;
				}))
				.then(ClientCommands.literal("dump").executes(ctx -> {
					try {
						Path file = DebugDump.write(client);
						feedback(ctx.getSource(), "Диагностический дамп (локально; может содержать тексты предметов и чата): " + file);
					} catch (Exception e) {
						feedback(ctx.getSource(), "Ошибка дампа: " + e.getMessage());
					}
					return 1;
				}))
				.then(ClientCommands.literal("report").executes(ctx -> {
					try {
						BaseValidator.Report r = BaseValidator.validate(client.base());
						Path file = client.configDir().resolve("check-report.txt");
						Files.writeString(file, r.text() + "\n", java.nio.charset.StandardCharsets.UTF_8);
						feedback(ctx.getSource(), "Отчёт: " + file + " (" + r.summary() + ")");
					} catch (Exception e) {
						feedback(ctx.getSource(), "Ошибка: " + e.getMessage());
					}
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
							feedback(ctx.getSource(), "Удалено автоматических переводов: " + n);
							return 1;
						}))
						.executes(ctx -> {
							feedback(ctx.getSource(), "Кэш: " + client.store().count() + " (автоматических " + client.store().countAuto() + ")");
							return 1;
						}))
				.then(ClientCommands.literal("update").executes(ctx -> {
					feedback(ctx.getSource(), "Проверяю обновление базы на GitHub…");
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
