package ru.skytranslate.core.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Загрузка/сохранение config.json и разрешение API-ключа без записи его в лог. */
public final class ConfigManager {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private final Path file;
	private Config config;

	public ConfigManager(Path configDir) {
		this.file = configDir.resolve("config.json");
	}

	public synchronized Config load() {
		if (config != null) return config;
		if (Files.exists(file)) {
			try {
				String json = Files.readString(file, StandardCharsets.UTF_8);
				Config parsed = GSON.fromJson(json, Config.class);
				if (parsed != null) config = parsed;
			} catch (Exception e) {
				// Битый конфиг не должен ронять игру: откладываем копию и берём значения по умолчанию.
				try {
					Files.copy(file, file.resolveSibling("config.json.broken-" + System.currentTimeMillis()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
				} catch (IOException ignored) { }
			}
		}
		if (config == null) {
			config = new Config();
			config.schema = 2;
			if (config.providers != null) config.providers.ensureDefaults();
		} else {
			boolean oldSchema = config.schema < 1;
			config.migrate();
			if (config.providers != null) config.providers.ensureDefaults();
			if (oldSchema) adoptLegacyKeyFile(config, false);
			if (config.update == null) config.update = new Config.Update();
			if (config.update.modRepo == null || config.update.modRepo.isBlank()) config.update.modRepo = "ukimaka/SkyTranslate";
		}
		save();
		return config;
	}

	public synchronized void save() {
		if (config == null) return;
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, GSON.toJson(config) + "\n", StandardCharsets.UTF_8);
		} catch (IOException e) {
			// Ошибка записи конфига не должна прерывать игру; сообщим в лог вызывающему слою.
		}
	}

	/** Ключ активного провайдера: его поле в config.json -> переменные окружения. */
	public String resolveApiKey() {
		Config c = config != null ? config : load();
		String active = c.providers == null || c.providers.active == null ? "gemini" : c.providers.active;
		return resolveApiKey(active);
	}

	/** Ключ конкретного провайдера (для проверки подключения из настроек). */
	public String resolveApiKey(String providerId) {
		Config c = config != null ? config : load();
		String id = providerId == null || providerId.isBlank() ? "gemini" : providerId;
		Config.ProviderPreset p = c.preset(id);
		if (p != null && p.apiKey != null && !p.apiKey.isBlank()) return p.apiKey.trim();

		String envName = switch (id) {
			case "gemini" -> "GEMINI_API_KEY";
			case "grok" -> "XAI_API_KEY";
			case "chatgpt" -> "OPENAI_API_KEY";
			case "deepseek" -> "DEEPSEEK_API_KEY";
			case "openrouter" -> "OPENROUTER_API_KEY";
			default -> null;
		};
		String env = System.getenv("SKYTRANSLATE_API_KEY");
		if ((env == null || env.isBlank()) && envName != null) env = System.getenv(envName);
		if (env != null && !env.isBlank()) return env.trim();

		return "";
	}

	/**
	 * Старый ключ DeepSeek лежал в ~/.config/skytranslate/deepseek_key. При первом запуске alpha.8
	 * переносим его в providers.deepseek.apiKey (config.json), чтобы карточка DeepSeek сразу работала
	 * и «Очистить ключ» действительно очищал его. Файл не удаляем — на случай отката версии.
	 */
	private static void adoptLegacyKeyFile(Config c, boolean newConfig) {
		try {
			if (c.providers == null) c.providers = new Config.Providers();
			c.providers.ensureDefaults();
			if (c.providers.deepseek.apiKey != null && !c.providers.deepseek.apiKey.isBlank()) return;
			Path fallback = Path.of(System.getProperty("user.home", "."), ".config", "skytranslate", "deepseek_key");
			if (!Files.exists(fallback)) return;
			String key = Files.readString(fallback, StandardCharsets.UTF_8).trim();
			if (key.isEmpty()) return;
			c.providers.deepseek.apiKey = key;
			if (newConfig) c.providers.active = "deepseek";
		} catch (Throwable ignored) { }
	}

	/** Есть ли хоть какой-то ключ у провайдера (поле, env или legacy-файл); локальному серверу ключ не нужен. */
	public boolean hasApiKey(String providerId) {
		if ("local".equals(providerId)) return true;
		return !resolveApiKey(providerId).isBlank();
	}

	public Path file() { return file; }

	public static String toJson(Config c) { return GSON.toJson(c); }
}
