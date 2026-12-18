package ru.skytranslate.core.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.prompt.LlmPrompt;
import ru.skytranslate.core.service.TranslationKind;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * OpenAI-совместимый клиент (DeepSeek по умолчанию). Сетевые вызовы — только из фоновых потоков сервиса.
 * Ключ никогда не пишется в лог и не возвращается в ошибках.
 */
public final class LlmClient {
	private final Config config;
	private final Supplier<String> apiKeySupplier;
	private final HttpClient http;

	public LlmClient(Config config, Supplier<String> apiKeySupplier) {
		this.config = config;
		this.apiKeySupplier = apiKeySupplier;
		this.http = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(15))
				.followRedirects(HttpClient.Redirect.NORMAL)
				.build();
	}

	private Config.ProviderPreset preset() {
		return config.activePreset();
	}

	private static boolean isDeepSeek(Config.ProviderPreset p) {
		return p != null && p.baseUrl != null && p.baseUrl.toLowerCase(java.util.Locale.ROOT).contains("deepseek");
	}

	/** Локальный OpenAI-совместимый сервер (Ollama/LM Studio/llama.cpp): ключ не требуется. */
	public static boolean isLocalUrl(String url) {
		if (url == null) return false;
		String u = url.toLowerCase(java.util.Locale.ROOT);
		return u.contains("127.0.0.1") || u.contains("localhost") || u.contains("[::1]") || u.contains("0.0.0.0");
	}

	public static boolean isLocal(Config.ProviderPreset p) {
		return p != null && isLocalUrl(p.baseUrl);
	}

	public boolean isConfigured() {
		Config.ProviderPreset p = preset();
		if (isLocal(p)) return p.baseUrl != null && !p.baseUrl.isBlank();
		String key = apiKeySupplier.get();
		return key != null && !key.isBlank();
	}

	public String model() {
		Config.ProviderPreset p = preset();
		return p == null || p.model == null ? "" : p.model;
	}

	/** Проверка подключения активного провайдера. */
	public String checkConnection() {
		return checkConnection(preset(), apiKeySupplier.get());
	}

	/**
	 * Проверка произвольного провайдера (карточка в настройках): GET /models; если endpoint
	 * не поддерживает список моделей (например, Gemini OpenAI-совместимый), делаем минимальный
	 * пробный запрос к /chat/completions. Ключ не попадает в сообщения об ошибках.
	 */
	public String checkConnection(Config.ProviderPreset provider, String key) {
		if (provider == null) return "Провайдер не выбран";
		boolean local = isLocal(provider);
		if (!local && (key == null || key.isBlank())) return "Ключ API не задан";
		try {
			String base = cleanBase(provider.baseUrl);
			if (base.isEmpty()) return "Не указан адрес API";
			String modelsUrl = base.endsWith("/chat/completions") ? base.substring(0, base.length() - "/chat/completions".length()) + "/models" : base + "/models";
			HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(modelsUrl))
					.timeout(Duration.ofSeconds(15))
					.header("Accept", "application/json")
					.header("User-Agent", "SkyTranslate/0.1")
					.GET();
			if (key != null && !key.isBlank()) rb.header("Authorization", "Bearer " + key);
			HttpRequest req = rb.build();
			HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (resp.statusCode() / 100 == 2) {
				java.util.List<String> ids = new java.util.ArrayList<>();
				try {
					JsonObject o = JsonParser.parseString(resp.body()).getAsJsonObject();
					if (o.has("data") && o.get("data").isJsonArray()) {
						for (JsonElement el : o.getAsJsonArray("data")) {
							if (el.isJsonObject() && el.getAsJsonObject().has("id")) ids.add(el.getAsJsonObject().get("id").getAsString());
						}
					}
				} catch (Exception ignored) { }
				String mdl = provider.model == null ? "" : provider.model.trim();
				if (!ids.isEmpty() && !mdl.isEmpty() && ids.stream().noneMatch(id -> id.equalsIgnoreCase(mdl))) {
					return "Подключение работает, но модели «" + mdl + "» нет в списке. Доступны: " + trim(String.join(", ", ids), 220);
				}
				return "Подключение работает" + (ids.isEmpty() ? "" : ". Доступные модели: " + trim(String.join(", ", ids), 220));
			}
			// Некоторые OpenAI-совместимые API (Gemini) не отдают /models — проверяем пробным запросом.
			if (resp.statusCode() == 404 || resp.statusCode() == 405 || resp.statusCode() == 400 || resp.statusCode() == 501) {
				String mdl = provider.model == null ? "" : provider.model.trim();
				if (mdl.isEmpty()) return "Не указана модель";
				String payload = "{\"model\":\"" + mdl.replace("\\", "\\\\").replace("\"", "\\\"") + "\",\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}],\"max_tokens\":1,\"stream\":false}";
				HttpRequest.Builder pb = HttpRequest.newBuilder(URI.create(endpoint(provider)))
						.timeout(Duration.ofSeconds(20))
						.header("Content-Type", "application/json")
						.header("Accept", "application/json")
						.header("User-Agent", "SkyTranslate/0.1")
						.POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
				if (key != null && !key.isBlank()) pb.header("Authorization", "Bearer " + key);
				HttpRequest probe = pb.build();
				HttpResponse<String> pr = http.send(probe, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				if (pr.statusCode() / 100 == 2) return "Подключение работает: модель отвечает";
				return userError(pr.statusCode(), pr.body());
			}
			return userError(resp.statusCode(), resp.body());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return "Проверка прервана";
		} catch (Exception e) {
			return "Нет связи: " + safeMessage(e);
		}
	}

	private static String cleanBase(String raw) {
		String base = raw == null ? "" : raw.trim();
		while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
		return base;
	}

	private static String endpoint(Config.ProviderPreset provider) {
		String base = cleanBase(provider == null ? "" : provider.baseUrl);
		if (base.isEmpty()) return "";
		if (base.endsWith("/chat/completions")) return base;
		return base + "/chat/completions";
	}

	public String endpoint() {
		return endpoint(preset());
	}

	/** Один батч-запрос. Блокирующий; вызывать только из executor. */
	public LlmBatchResult translate(List<LlmItem> items, String context, String systemPrompt) {
		if (items.isEmpty()) return new LlmBatchResult(true, Map.of(), 0, 0, "", 200);
		String key = apiKeySupplier.get();
		Config.ProviderPreset preset = preset();
		if ((key == null || key.isBlank()) && !isLocal(preset)) return LlmBatchResult.error("Ключ API не задан", 0);
		String ep = endpoint(preset);
		if (ep.isEmpty()) return LlmBatchResult.error("Не указан адрес API", 0);
		String userJson = buildUserJson(items, context);
		String payload = buildPayload(systemPrompt, userJson, preset);
		String lastError = "";
		int lastStatus = 0;
		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(ep))
						.timeout(Duration.ofSeconds(Math.max(5, config.provider.timeoutSeconds)))
						.header("Content-Type", "application/json")
						.header("Accept", "application/json")
						.header("User-Agent", "SkyTranslate/0.1")
						.POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
				if (key != null && !key.isBlank()) rb.header("Authorization", "Bearer " + key);
				HttpRequest req = rb.build();
				HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				lastStatus = resp.statusCode();
				String body = resp.body() == null ? "" : resp.body();
				if (lastStatus / 100 == 2) {
					return parseResponse(body, items);
				}
				lastError = userError(lastStatus, body);
				if (lastStatus == 401 || lastStatus == 403 || lastStatus == 400) {
					// 400 не повторяем: чаще всего это проблема конфига/модели/thinking; текст ошибки в UI.
					return LlmBatchResult.error(lastError, lastStatus);
				}
				if (lastStatus == 429 || lastStatus >= 500) {
					long wait = retryAfterMs(resp) > 0 ? retryAfterMs(resp) : (attempt == 0 ? 1200L : 2500L);
					try { Thread.sleep(wait); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return LlmBatchResult.error("Запрос прерван", lastStatus); }
					continue;
				}
				return LlmBatchResult.error(lastError, lastStatus);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return LlmBatchResult.error("Запрос прерван", lastStatus);
			} catch (IOException | RuntimeException e) {
				lastError = "Сеть/провайдер: " + safeMessage(e);
				lastStatus = 0;
				if (attempt == 0) {
					try { Thread.sleep(800L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
				}
			}
		}
		return LlmBatchResult.error(lastError.isEmpty() ? "Провайдер недоступен" : lastError, lastStatus);
	}

	/** Результат обычного (не-JSON) ответа модели — для Deep translate и других разборов. */
	public record CompletionResult(boolean ok, String text, int promptTokens, int completionTokens, String error, int httpStatus) {}

	/** Один обычный запрос к модели (без JSON-контракта). Блокирующий; только из фонового потока. */
	public CompletionResult complete(String systemPrompt, String userPrompt, int maxTokens) {
		String key = apiKeySupplier.get();
		Config.ProviderPreset preset = preset();
		if ((key == null || key.isBlank()) && !isLocal(preset)) return new CompletionResult(false, "", 0, 0, "Ключ API не задан", 0);
		String ep = endpoint(preset);
		if (ep.isEmpty()) return new CompletionResult(false, "", 0, 0, "Не указан адрес API", 0);
		String payload = buildPlainPayload(systemPrompt, userPrompt, maxTokens, preset);
		String lastError = "";
		int lastStatus = 0;
		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(ep))
						.timeout(Duration.ofSeconds(Math.max(10, config.provider.timeoutSeconds)))
						.header("Content-Type", "application/json")
						.header("Accept", "application/json")
						.header("User-Agent", "SkyTranslate/0.1")
						.POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
				if (key != null && !key.isBlank()) rb.header("Authorization", "Bearer " + key);
				HttpRequest req = rb.build();
				HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
				lastStatus = resp.statusCode();
				String body = resp.body() == null ? "" : resp.body();
				if (lastStatus / 100 == 2) {
					try {
						JsonObject root = JsonParser.parseString(body).getAsJsonObject();
						int pt = 0, ct = 0;
						if (root.has("usage") && root.get("usage").isJsonObject()) {
							JsonObject u = root.getAsJsonObject("usage");
							pt = optInt(u, "prompt_tokens");
							ct = optInt(u, "completion_tokens");
						}
						String content = null;
						if (root.has("choices") && root.get("choices").isJsonArray() && !root.getAsJsonArray("choices").isEmpty()) {
							JsonObject c = root.getAsJsonArray("choices").get(0).getAsJsonObject();
							if (c.has("message") && c.get("message").isJsonObject()) {
								JsonObject m = c.getAsJsonObject("message");
								if (m.has("content") && !m.get("content").isJsonNull()) content = m.get("content").getAsString();
							}
						}
						if (content == null || content.isBlank()) return new CompletionResult(false, "", pt, ct, "Пустой ответ модели", 200);
						content = content.trim();
						// Убираем случайные знаки ударения; markdown-обёртку не навязываем.
						content = content.replace("\u0301", "").replace("\u0341", "");
						return new CompletionResult(true, content, pt, ct, "", 200);
					} catch (Exception e) {
						return new CompletionResult(false, "", 0, 0, "Некорректный ответ модели: " + safeMessage(e), 200);
					}
				}
				lastError = userError(lastStatus, body);
				if (lastStatus == 401 || lastStatus == 403 || lastStatus == 400) return new CompletionResult(false, "", 0, 0, lastError, lastStatus);
				if (lastStatus == 429 || lastStatus >= 500) {
					long wait = retryAfterMs(resp) > 0 ? retryAfterMs(resp) : (attempt == 0 ? 1200L : 2500L);
					try { Thread.sleep(wait); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return new CompletionResult(false, "", 0, 0, "Запрос прерван", lastStatus); }
					continue;
				}
				return new CompletionResult(false, "", 0, 0, lastError, lastStatus);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return new CompletionResult(false, "", 0, 0, "Запрос прерван", lastStatus);
			} catch (IOException | RuntimeException e) {
				lastError = "Сеть/провайдер: " + safeMessage(e);
				lastStatus = 0;
				if (attempt == 0) {
					try { Thread.sleep(800L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
				}
			}
		}
		return new CompletionResult(false, "", 0, 0, lastError.isEmpty() ? "Провайдер недоступен" : lastError, lastStatus);
	}

	private String buildPlainPayload(String systemPrompt, String userPrompt, int maxTokens, Config.ProviderPreset preset) {
		JsonObject root = new JsonObject();
		root.addProperty("model", preset == null || preset.model == null ? "" : preset.model);
		root.addProperty("temperature", Math.min(0.6, Math.max(0.0, config.provider.temperature + 0.1)));
		root.addProperty("max_tokens", Math.max(128, Math.min(4000, maxTokens)));
		root.addProperty("stream", false);
		JsonArray messages = new JsonArray();
		JsonObject sys = new JsonObject();
		sys.addProperty("role", "system");
		sys.addProperty("content", systemPrompt);
		messages.add(sys);
		JsonObject user = new JsonObject();
		user.addProperty("role", "user");
		user.addProperty("content", userPrompt);
		messages.add(user);
		root.add("messages", messages);
		if (isDeepSeek(preset)) {
			JsonObject thinking = new JsonObject();
			thinking.addProperty("type", "disabled");
			root.add("thinking", thinking);
		}
		return root.toString();
	}

	private String buildUserJson(List<LlmItem> items, String context) {
		JsonObject root = new JsonObject();
		root.addProperty("context", context == null ? "" : context);
		JsonArray arr = new JsonArray();
		for (LlmItem it : items) {
			JsonObject o = new JsonObject();
			o.addProperty("id", it.id());
			o.addProperty("kind", it.kind() == null ? "text" : it.kind().id);
			o.addProperty("text", it.maskedText());
			arr.add(o);
		}
		root.add("items", arr);
		return root.toString();
	}

	private String buildPayload(String systemPrompt, String userJson, Config.ProviderPreset preset) {
		JsonObject root = new JsonObject();
		root.addProperty("model", preset == null || preset.model == null ? "" : preset.model);
		root.addProperty("temperature", config.provider.temperature);
		root.addProperty("max_tokens", config.provider.maxTokens);
		root.addProperty("stream", false);
		JsonArray messages = new JsonArray();
		JsonObject sys = new JsonObject();
		sys.addProperty("role", "system");
		sys.addProperty("content", systemPrompt);
		messages.add(sys);
		JsonObject user = new JsonObject();
		user.addProperty("role", "user");
		user.addProperty("content", userJson);
		messages.add(user);
		root.add("messages", messages);
		if (isDeepSeek(preset)) {
			JsonObject thinking = new JsonObject();
			thinking.addProperty("type", "disabled");
			root.add("thinking", thinking);
		}
		return root.toString();
	}

	private LlmBatchResult parseResponse(String body, List<LlmItem> items) {
		try {
			JsonObject root = JsonParser.parseString(body).getAsJsonObject();
			int promptTokens = 0, completionTokens = 0;
			if (root.has("usage") && root.get("usage").isJsonObject()) {
				JsonObject u = root.getAsJsonObject("usage");
				promptTokens = optInt(u, "prompt_tokens");
				completionTokens = optInt(u, "completion_tokens");
			}
			String content = null;
			if (root.has("choices") && root.get("choices").isJsonArray() && !root.getAsJsonArray("choices").isEmpty()) {
				JsonObject c = root.getAsJsonArray("choices").get(0).getAsJsonObject();
				if (c.has("message") && c.get("message").isJsonObject()) {
					JsonObject m = c.getAsJsonObject("message");
					if (m.has("content") && !m.get("content").isJsonNull()) content = m.get("content").getAsString();
				}
			}
			if (content == null || content.isBlank()) {
				return new LlmBatchResult(false, Map.of(), promptTokens, completionTokens, "Пустой ответ модели", 200);
			}
			String json = extractJson(content);
			JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
			JsonObject map = parsed;
			if (parsed.has("translations") && parsed.get("translations").isJsonObject()) map = parsed.getAsJsonObject("translations");
			Map<String, String> out = new LinkedHashMap<>();
			for (LlmItem it : items) {
				if (map.has(it.id()) && map.get(it.id()).isJsonPrimitive()) {
					out.put(it.id(), map.get(it.id()).getAsString());
				}
			}
			if (out.isEmpty()) {
				return new LlmBatchResult(false, Map.of(), promptTokens, completionTokens, "В ответе нет переводов", 200);
			}
			return new LlmBatchResult(true, out, promptTokens, completionTokens, "", 200);
		} catch (Exception e) {
			return new LlmBatchResult(false, Map.of(), 0, 0, "Некорректный JSON от модели: " + safeMessage(e), 200);
		}
	}

	/** Модель иногда оборачивает JSON в ```json ... ``` или добавляет текст вокруг. */
	private static String extractJson(String content) {
		String s = content.trim();
		if (s.startsWith("```")) {
			int nl = s.indexOf('\n');
			if (nl >= 0) s = s.substring(nl + 1);
			int end = s.lastIndexOf("```");
			if (end >= 0) s = s.substring(0, end);
			s = s.trim();
		}
		int a = s.indexOf('{');
		int b = s.lastIndexOf('}');
		if (a >= 0 && b > a) return s.substring(a, b + 1);
		return s;
	}

	private static int optInt(JsonObject o, String key) {
		try { return o.has(key) ? o.get(key).getAsInt() : 0; } catch (Exception e) { return 0; }
	}

	private static long retryAfterMs(HttpResponse<?> resp) {
		try {
			String v = resp.headers().firstValue("Retry-After").orElse("");
			if (v.isBlank()) return 0;
			return Math.min(10_000L, Long.parseLong(v.trim()) * 1000L);
		} catch (Exception e) { return 0; }
	}

	private static String userError(int status, String body) {
		if (status == 401 || status == 403) return "Неверный ключ API или нет доступа (HTTP " + status + ")";
		if (status == 429) return "Лимит запросов провайдера (HTTP 429)";
		if (status == 400) {
			String detail = "";
			try {
				JsonObject o = JsonParser.parseString(body).getAsJsonObject();
				if (o.has("error") && o.get("error").isJsonObject()) {
					JsonObject e = o.getAsJsonObject("error");
					if (e.has("message")) detail = e.get("message").getAsString();
				}
			} catch (Exception ignored) { }
			return "Провайдер отклонил запрос (HTTP 400)" + (detail.isBlank() ? "" : ": " + trim(detail, 200));
		}
		if (status >= 500) return "Ошибка провайдера (HTTP " + status + ")";
		return "HTTP " + status;
	}

	private static String trim(String s, int max) { return s.length() <= max ? s : s.substring(0, max) + "…"; }

	/** Не раскрывает ключ; обрезает длинные сообщения. */
	private static String safeMessage(Throwable e) {
		String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
		return trim(m, 200);
	}
}
