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
		if (config == null) config = new Config();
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

	/** Ключ: config -> env SKYTRANSLATE_API_KEY -> ~/.config/skytranslate/deepseek_key. */
	public String resolveApiKey() {
		Config c = config != null ? config : load();
		if (c.provider.apiKey != null && !c.provider.apiKey.isBlank()) return c.provider.apiKey.trim();
		String env = System.getenv("SKYTRANSLATE_API_KEY");
		if (env != null && !env.isBlank()) return env.trim();
		Path fallback = Path.of(System.getProperty("user.home", "."), ".config", "skytranslate", "deepseek_key");
		try {
			if (Files.exists(fallback)) {
				String key = Files.readString(fallback, StandardCharsets.UTF_8).trim();
				if (!key.isEmpty()) return key;
			}
		} catch (IOException ignored) { }
		return "";
	}

	public Path file() { return file; }

	public static String toJson(Config c) { return GSON.toJson(c); }
}
