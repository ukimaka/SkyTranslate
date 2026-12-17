package ru.skytranslate.mc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CachePathsTest {
	@Test
	void legacyCacheFolderIsRenamedToSkytranslateCache(@TempDir Path dir) throws Exception {
		Path game = dir.resolve("game");
		Path legacy = game.resolve("skytranslate");
		Files.createDirectories(legacy.resolve("exports"));
		Files.writeString(legacy.resolve("skytranslate.db"), "db", StandardCharsets.UTF_8);
		Files.writeString(legacy.resolve("exports").resolve("cache.json"), "{}", StandardCharsets.UTF_8);

		Path resolved = CachePaths.resolve(game);
		assertEquals(game.resolve("skytranslate-cache"), resolved);
		assertFalse(Files.exists(legacy), "старая папка должна быть переименована");
		assertTrue(Files.exists(resolved.resolve("skytranslate.db")));
		assertEquals("{}", Files.readString(resolved.resolve("exports").resolve("cache.json")));
		// Повторный вызов стабилен.
		assertEquals(resolved, CachePaths.resolve(game));
	}

	@Test
	void existingNewFolderWinsAndLegacyIsUntouched(@TempDir Path dir) throws Exception {
		Path game = dir.resolve("game");
		Path legacy = game.resolve("skytranslate");
		Path target = game.resolve("skytranslate-cache");
		Files.createDirectories(legacy);
		Files.createDirectories(target);
		Files.writeString(legacy.resolve("old.db"), "old", StandardCharsets.UTF_8);
		Files.writeString(target.resolve("new.db"), "new", StandardCharsets.UTF_8);

		assertEquals(target, CachePaths.resolve(game));
		assertTrue(Files.exists(legacy.resolve("old.db")), "старую папку при наличии новой не трогаем");
		assertTrue(Files.exists(target.resolve("new.db")));
	}

	@Test
	void noFoldersYieldsTargetPath(@TempDir Path dir) {
		Path game = dir.resolve("game");
		assertEquals(game.resolve("skytranslate-cache"), CachePaths.resolve(game));
	}
}
