package ru.skytranslate.core.update;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import ru.skytranslate.core.config.Config;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ModReleaseCheckerTest {
	@Test
	void picksHighestPublishedVersionIncludingPrereleasesAndIgnoresDrafts() throws Exception {
		String releases = """
				[
				  {"tag_name":"v0.1.0-alpha.10","html_url":"https://github.com/ukimaka/SkyTranslate/releases/tag/v0.1.0-alpha.10","draft":true},
				  {"tag_name":"v0.2.0","html_url":"https://github.com/ukimaka/SkyTranslate/releases/tag/v0.2.0","draft":true},
				  {"tag_name":"v0.1.0-alpha.9","html_url":"https://github.com/ukimaka/SkyTranslate/releases/tag/v0.1.0-alpha.9","draft":false,"prerelease":true}
				]
				""";
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/repos/ukimaka/SkyTranslate/releases", ex -> {
			byte[] out = releases.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, out.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(out); }
		});
		server.start();
		try {
			Config cfg = new Config();
			cfg.update.apiBase = "http://127.0.0.1:" + server.getAddress().getPort();
			ModReleaseChecker checker = new ModReleaseChecker();
			ModReleaseChecker.Result r = checker.check(cfg, "0.1.0-alpha.8");
			assertTrue(r.updateAvailable());
			assertEquals("0.1.0-alpha.9", r.latestVersion());
			assertTrue(r.releaseUrl().endsWith("v0.1.0-alpha.9"));
			ModReleaseChecker.Result same = checker.check(cfg, "0.1.0-alpha.9");
			assertFalse(same.updateAvailable());
		} finally {
			server.stop(0);
		}
	}

	@Test
	void errorsAreReturnedQuietly() {
		Config cfg = new Config();
		cfg.update.apiBase = "http://127.0.0.1:1";
		ModReleaseChecker.Result r = new ModReleaseChecker().check(cfg, "0.1.0-alpha.8");
		assertFalse(r.updateAvailable());
		assertFalse(r.error().isBlank());
	}
}
