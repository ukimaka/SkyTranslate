package ru.skytranslate.mc;

import ru.skytranslate.SkyTranslateMod;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * Папка кэша мода в каталоге игры: {@code skytranslate-cache} (БД переводов, native, exports, dumps).
 * Настройки, база и agents.md по-прежнему лежат в {@code config/skytranslate}.
 *
 * <p>При первом запуске alpha.9 старая папка {@code skytranslate} автоматически переименовывается
 * в {@code skytranslate-cache}; если переименование невозможно (файл занят/другая ФС), содержимое
 * копируется, после чего используется новая папка. Если новая папка уже есть, старая не трогается.</p>
 */
public final class CachePaths {
	private CachePaths() {}

	public static final String CACHE_DIR_NAME = "skytranslate-cache";
	public static final String LEGACY_DIR_NAME = "skytranslate";

	/** Вернуть актуальную папку кэша, при необходимости мигрировав старую. */
	public static Path resolve(Path gameDir) {
		if (gameDir == null) return Path.of(CACHE_DIR_NAME);
		Path target = gameDir.resolve(CACHE_DIR_NAME);
		Path legacy = gameDir.resolve(LEGACY_DIR_NAME);
		try {
			if (Files.exists(target) || !Files.isDirectory(legacy)) return target;
			try {
				Files.move(legacy, target);
				SkyTranslateMod.LOGGER.info("Cache folder migrated: {} -> {}", legacy.getFileName(), target.getFileName());
				return target;
			} catch (Exception moveErr) {
				SkyTranslateMod.LOGGER.warn("Cache folder move failed ({}); copying files", moveErr.toString());
				copyTree(legacy, target);
				if (Files.isDirectory(target)) {
					SkyTranslateMod.LOGGER.info("Cache folder copied: {} -> {}", legacy.getFileName(), target.getFileName());
					return target;
				}
				SkyTranslateMod.LOGGER.warn("Cache folder copy failed; using legacy folder {}", legacy);
				return legacy;
			}
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Cache folder resolve failed: {}", t.toString());
			return target;
		}
	}

	private static void copyTree(Path from, Path to) throws IOException {
		Files.walkFileTree(from, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
				Files.createDirectories(to.resolve(from.relativize(dir).toString()));
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				Path dest = to.resolve(from.relativize(file).toString());
				Files.createDirectories(dest.getParent());
				Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
				return FileVisitResult.CONTINUE;
			}
		});
	}
}
