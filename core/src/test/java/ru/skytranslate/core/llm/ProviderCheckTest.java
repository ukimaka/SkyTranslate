package ru.skytranslate.core.llm;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import ru.skytranslate.core.config.Config;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ProviderCheckTest {
	@Test
	void noKeyAndNoUrlGiveClearRussianMessages() {
		LlmClient client = new LlmClient(new Config(), () -> "");
		assertEquals("Ключ API не задан", client.checkConnection(new Config.ProviderPreset("http://x", "m", ""), ""));
		assertEquals("Не указан адрес API", client.checkConnection(new Config.ProviderPreset("", "m", "k"), "k"));
	}

	@Test
	void checksModelsListAndReportsMissingModel() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/models", ex -> {
			byte[] out = "{\"data\":[{\"id\":\"my-model\"}]}".getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, out.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(out); }
		});
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			LlmClient client = new LlmClient(new Config(), () -> "key");
			String ok = client.checkConnection(new Config.ProviderPreset(base, "my-model", ""), "key");
			assertTrue(ok.startsWith("Подключение работает"), ok);
			String wrong = client.checkConnection(new Config.ProviderPreset(base, "other-model", ""), "key");
			assertTrue(wrong.contains("нет в списке"), wrong);
		} finally {
			server.stop(0);
		}
	}

	@Test
	void fallsBackToTinyChatProbeWhenModelsEndpointUnsupported() throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/models", ex -> {
			ex.sendResponseHeaders(404, -1); ex.close();
		});
		server.createContext("/chat/completions", ex -> {
			byte[] out = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"ok\"}}]}".getBytes(StandardCharsets.UTF_8);
			ex.getResponseHeaders().add("Content-Type", "application/json");
			ex.sendResponseHeaders(200, out.length);
			try (OutputStream os = ex.getResponseBody()) { os.write(out); }
		});
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			LlmClient client = new LlmClient(new Config(), () -> "key");
			String ok = client.checkConnection(new Config.ProviderPreset(base, "some-model", ""), "key");
			assertTrue(ok.contains("модель отвечает"), ok);
		} finally {
			server.stop(0);
		}
	}
}
