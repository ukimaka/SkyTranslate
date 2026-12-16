package ru.skytranslate.core.validate;

import org.junit.jupiter.api.Test;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.data.BaseLoader;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RealBaseReportTest {
	@Test
	void realSnapshotHasNoValidationErrors() throws Exception {
		Path dir = Path.of("../data_snapshot").toAbsolutePath().normalize();
		if (!Files.isDirectory(dir)) dir = Path.of("/home/baka/SkyTranslate-code/data_snapshot");
		org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(dir), "нет data_snapshot");
		BaseData base = BaseLoader.loadDirectory(dir);
		BaseValidator.Report r = BaseValidator.validate(base);
		System.out.println(r.text());
		assertEquals(0, r.errors(), "в реальной базе не должно быть ошибок проверки");
	}
}
