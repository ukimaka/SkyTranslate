package ru.skytranslate.core.update;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.skytranslate.core.config.Config;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DataUpdaterManifestTest {
	@Test
	void manifestIsReadEvenWhenServedAsOctetStreamAndLargerThan4k(@TempDir Path dir) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		int port = server.getAddress().getPort();
		String base = "http://127.0.0.1:" + port;
		byte[] dummyZip = new byte[]{'P', 'K', 5, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
		// Манифест с большим отступом: > 4096 байт, Content-Type octet-stream, как у GitHub release asset.
		String manifest = "{\"format_version\":1,\"data_version\":999999999999,\"asset\":\"dummy.zip\",\"sha256\":\""
				+ DataUpdater.sha256(dummyZip) + "\",\"pad\":\"" + "x".repeat(5000) + "\"}";
		byte[] manifestBytes = manifest.getBytes(StandardCharsets.UTF_8);
		server.createContext("/repos/o/r/releases/latest", ex -> {
			String body = "{\"assets\":[{\"name\":\"manifest.json\",\"browser_download_url\":\"" + base + "/manifest.json\"},"
					+ "{\"name\":\"dummy.zip\",\"browser_download_url\":\"" + base + "/dummy.zip\"}]}";
			byte[] b = body.getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, b.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(b); }
		});
		server.createContext("/manifest.json", ex -> {
			ex.getResponseHeaders().add("Content-Type", "application/octet-stream");
			ex.sendResponseHeaders(200, manifestBytes.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(manifestBytes); }
		});
		server.createContext("/dummy.zip", ex -> {
			ex.getResponseHeaders().add("Content-Type", "application/zip");
			ex.sendResponseHeaders(200, dummyZip.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(dummyZip); }
		});
		server.start();
		try {
			Config cfg = new Config();
			cfg.update.apiBase = base;
			cfg.update.repo = "o/r";
			DataUpdater updater = new DataUpdater(cfg, dir, "1");
			DataUpdater.Outcome o = updater.checkAndUpdate();
			assertFalse(o.updated());
			assertFalse(o.message().contains("Not a JSON Object"), "манифест должен декодироваться: " + o.message());
			// Дошли до проверки содержимого ZIP — значит manifest.json успешно прочитан.
			assertTrue(o.message().contains("обязательных файлов") || o.message().contains("Новая база"), o.message());
		} finally {
			server.stop(0);
		}
	}
}
