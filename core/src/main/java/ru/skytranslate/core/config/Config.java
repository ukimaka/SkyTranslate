package ru.skytranslate.core.config;

/**
 * Пользовательские настройки SkyTranslate. Хранятся в config/skytranslate/config.json.
 * Поля намеренно простые: Gson сериализует их напрямую, а экран настроек меняет значения.
 *
 * <p>Старые поля (surfaces, chat.playerMode, provider.baseUrl/model/apiKey, forceLlmEverything)
 * оставлены только для чтения прежних конфигов и миграции; новый интерфейс работает с
 * {@link Groups}, {@link Providers} и {@link Keys}.</p>
 */
public final class Config {
	/** Версия схемы настроек; 0 — старый конфиг до alpha.8, 1 — актуальный. */
	public int schema = 0;

	public boolean enabled = true;
	public boolean safeMode = false;
	/** Устарело: переводить везде больше нельзя, мод работает только на Hypixel. */
	public boolean translateEverywhere = false;
	/** Устарело: показ оригинала по Alt работает всегда (клавиша настраивается в Keys). */
	public boolean showOriginalOnAlt = true;
	/**
	 * «Включить Нейросетевой перевод» — главный выключатель нейросети.
	 * По умолчанию выключен: работают только ручные переводы из базы.
	 * При включении не затрагивает ручные переводы, подтверждённые в базе.
	 */
	public boolean llmEnabled = false;
	/** Устарело: «Переводить всё через LLM» удалено из интерфейса и больше не действует. */
	public boolean forceLlmEverything = false;
	/** Показывать непроверенные переводы (REVIEW). */
	public boolean showReview = false;
	/** Собирать встреченные строки без перевода (скрытый сбор для отладки). */
	public boolean collectMissing = true;
	public boolean debug = false;

	public Groups groups = new Groups();
	/** Устарело: отдельные поверхности заменены деревом групп. */
	public Surfaces surfaces = new Surfaces();
	/** Устарело: сообщения игроков теперь в groups.playerMessages; контекст NPC всегда полный. */
	public Chat chat = new Chat();
	/** Общие параметры нейросети (температура, лимиты, таймаут) и устаревшие поля провайдера. */
	public Provider provider = new Provider();
	/** Настройки провайдеров по отдельности: активный + адрес/модель/ключ каждого. */
	public Providers providers = new Providers();
	public Update update = new Update();
	public Limits limits = new Limits();
	public Wiki wiki = new Wiki();
	public Keys keys = new Keys();

	/** Группы перевода — то, что показывает раскрывающееся дерево во вкладке «Группы перевода». */
	public static final class Groups {
		// Предметы
		public boolean itemNames = true;
		public boolean itemStats = true;
		public boolean itemLore = true;
		public boolean abilities = true;
		// Чат
		public boolean npcDialogue = true;
		public boolean playerMessages = false;
		public boolean systemMessages = true;
		// Сущности
		public boolean mobs = true;
		public boolean npcs = true;
		// Другое
		public boolean otherModsMenus = true;
		/** Отдельный тумблер Custom Scoreboard (раньше входил в otherModsMenus). */
		public boolean customScoreboard = true;
		public boolean containerTitles = true;
		public boolean bossBar = true;
		public boolean signs = true;
		public boolean locations = true;

		// Устаревшие поля старых конфигов (не показываются в интерфейсе).
		public boolean abilityLore = true;
		public boolean enchantments = true;
		public boolean reforges = true;
		public boolean stats = true;
		public boolean skills = true;
		public boolean rarities = true;
		public boolean ui = true;
		public boolean vanillaNames = true;
	}

	/** Устаревшие отдельные переключатели поверхностей; оставлены для чтения старых конфигов. */
	public static final class Surfaces {
		public boolean tooltips = true;
		public boolean chat = true;
		public boolean menus = true;
		public boolean sidebar = true;
		public boolean tab = true;
		public boolean actionBar = true;
		public boolean titles = true;
		public boolean bossBar = true;
		public boolean entityNames = true;
		public boolean signs = true;
	}

	public static final class Chat {
		/** Устарело: OFF/ALL/HOVER; теперь groups.playerMessages (вкл. — переводить, выкл. — нет). */
		public String playerMode = "OFF";
		public boolean hoverOriginal = true;
		/** Устарело: контекст диалога с NPC теперь всегда полный. */
		public int contextLines = 3;
	}

	/** Общие параметры нейросети. Устаревшие baseUrl/model/apiKey остаются для миграции старых конфигов. */
	public static final class Provider {
		public String baseUrl = "https://api.deepseek.com";
		public String apiKey = "";
		public String model = "deepseek-flash";
		public double temperature = 0.2;
		public int maxTokens = 1500;
		public int timeoutSeconds = 45;
		/** 0 — без ограничений. */
		public int dailyRequests = 0;
		/** 0 — без ограничений. */
		public int dailyTokens = 0;
	}

	/** Настройки одного провайдера. */
	public static final class ProviderPreset {
		public String baseUrl = "";
		public String model = "";
		public String apiKey = "";

		public ProviderPreset() { }

		public ProviderPreset(String baseUrl, String model, String apiKey) {
			this.baseUrl = baseUrl;
			this.model = model;
			this.apiKey = apiKey;
		}
	}

	/** Провайдеры по отдельности. active — id выбранного провайдера. */
	public static final class Providers {
		public String active = "gemini";
		public ProviderPreset gemini = new ProviderPreset("https://generativelanguage.googleapis.com/v1beta/openai", "gemini-helium", "");
		public ProviderPreset grok = new ProviderPreset("https://api.x.ai/v1", "grok-4.7", "");
		public ProviderPreset chatgpt = new ProviderPreset("https://api.openai.com/v1", "gpt-6.3-astra", "");
		public ProviderPreset deepseek = new ProviderPreset("https://api.deepseek.com", "deepseek-flash", "");
		public ProviderPreset openrouter = new ProviderPreset("https://openrouter.ai/api/v1", "google/gemini-helium", "");
		/** Локальный OpenAI-совместимый сервер (Ollama, LM Studio, llama.cpp); ключ не требуется. */
		public ProviderPreset local = new ProviderPreset("http://127.0.0.1:11434/v1", "qwen3.5:9b", "");
		public ProviderPreset custom = new ProviderPreset("", "", "");

		/** Восстановить отсутствующие/пустые значения после чтения старого или частичного JSON. */
		public void ensureDefaults() {
			if (active == null || active.isBlank()) active = "gemini";
			gemini = ensure("gemini", gemini, "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-helium");
			grok = ensure("grok", grok, "https://api.x.ai/v1", "grok-4.7");
			chatgpt = ensure("chatgpt", chatgpt, "https://api.openai.com/v1", "gpt-6.3-astra");
			deepseek = ensure("deepseek", deepseek, "https://api.deepseek.com", "deepseek-flash");
			openrouter = ensure("openrouter", openrouter, "https://openrouter.ai/api/v1", "google/gemini-helium");
			local = ensure("local", local, "http://127.0.0.1:11434/v1", "qwen3.5:9b");
			if (custom == null) custom = new ProviderPreset("", "", "");
			if (custom.baseUrl == null) custom.baseUrl = "";
			if (custom.model == null) custom.model = "";
			if (custom.apiKey == null) custom.apiKey = "";
			if (byId(active) == null) active = "gemini";
		}

		private static ProviderPreset ensure(String id, ProviderPreset p, String url, String model) {
			if (p == null) p = new ProviderPreset(url, model, "");
			if (p.baseUrl == null || p.baseUrl.isBlank()) p.baseUrl = url;
			if (p.model == null || p.model.isBlank()) p.model = model;
			if (p.apiKey == null) p.apiKey = "";
			return p;
		}

		public ProviderPreset byId(String id) {
			if (id == null) return null;
			return switch (id) {
				case "gemini" -> gemini;
				case "grok" -> grok;
				case "chatgpt" -> chatgpt;
				case "deepseek" -> deepseek;
				case "openrouter" -> openrouter;
				case "local" -> local;
				case "custom" -> custom;
				default -> null;
			};
		}
	}

	public static final class Update {
		/** Автообновление базы переводов (не мода). */
		public boolean autoUpdate = true;
		public int intervalHours = 24;
		public String repo = "ukimaka/SkyTranslate-data";
		public String apiBase = "https://api.github.com";
		public long lastCheckEpoch = 0L;
		public String installedVersion = "";
		/** Репозиторий кода для предупреждения о новой версии мода в чате. */
		public String modRepo = "ukimaka/SkyTranslate";
	}

	public static final class Wiki {
		public boolean enabled = true;
		/** OFF | ON_DEMAND | AUTO | ALWAYS. */
		public String mode = "AUTO";
		public int maxPages = 2;
		public int timeoutSeconds = 12;
		public int maxChars = 2600;
	}

	public static final class Limits {
		public int maxQueue = 64;
		public int maxBatchItems = 40;
		public int maxBatchChars = 6000;
		public int memoryLruSize = 5000;
	}

	/** Клавиши, которые не хранятся в стандартных настройках управления Minecraft. */
	public static final class Keys {
		/**
		 * Клавиша показа оригинала: -1 — Alt (левая/правая, по умолчанию), -2 — не задана,
		 * иначе код клавиши InputConstants/GLFW.
		 */
		public int originalKey = -1;
	}

	/** Эффективный активный провайдер. */
	public ProviderPreset activePreset() {
		if (providers == null) {
			providers = new Providers();
		}
		providers.ensureDefaults();
		ProviderPreset p = providers.byId(providers.active);
		if (p == null) {
			providers.active = "gemini";
			p = providers.gemini;
		}
		return p;
	}

	public ProviderPreset preset(String id) {
		if (providers == null) providers = new Providers();
		providers.ensureDefaults();
		return providers.byId(id);
	}

	/** Миграция конфига (schema 0 → 1 → 2) в актуальную схему. Идемпотентна. */
	public void migrate() {
		if (providers == null) providers = new Providers();
		providers.ensureDefaults();
		if (groups == null) groups = new Groups();
		if (schema < 1) {
			// 1. Провайдер: старые baseUrl/model/apiKey переносим в подходящую карточку.
			if (provider == null) provider = new Provider();
			String legacyUrl = provider.baseUrl == null ? "" : provider.baseUrl.trim();
			String targetId = providerIdForUrl(legacyUrl);
			ProviderPreset target = providers.byId(targetId);
			if (target != null) {
				if (!legacyUrl.isEmpty()) target.baseUrl = legacyUrl;
				if (provider.model != null && !provider.model.isBlank()) target.model = provider.model.trim();
				if (provider.apiKey != null && !provider.apiKey.isBlank()) target.apiKey = provider.apiKey.trim();
				providers.active = targetId;
			}
			provider.apiKey = "";
			// старые дефолтные лимиты 500/2 000 000 -> без ограничений (0)
			if (provider.dailyRequests == 500) provider.dailyRequests = 0;
			if (provider.dailyTokens == 2_000_000) provider.dailyTokens = 0;

			// 2. Группы: переносим выключенные старые поверхности в новые группы.
			if (surfaces != null) {
				if (!surfaces.menus) groups.containerTitles = false;
				if (!surfaces.bossBar) groups.bossBar = false;
				if (!surfaces.signs) groups.signs = false;
				if (!surfaces.entityNames) {
					groups.mobs = false;
					groups.npcs = false;
				}
			}
			if (chat != null && chat.playerMode != null && !"OFF".equalsIgnoreCase(chat.playerMode.trim())) {
				groups.playerMessages = true;
			}
			// 3. Удалённые/скрытые переключатели и новый главный выключатель нейросети.
			llmEnabled = false;
			translateEverywhere = false;
			forceLlmEverything = false;
			collectMissing = true;
			showOriginalOnAlt = true;
			if (keys == null) keys = new Keys();
			if (keys.originalKey == 0) keys.originalKey = -1;
			if (update == null) update = new Update();
			if (update.modRepo == null || update.modRepo.isBlank()) update.modRepo = "ukimaka/SkyTranslate";
			if (wiki == null) wiki = new Wiki();
			if (limits == null) limits = new Limits();
			schema = 1;
		}
		if (schema < 2) {
			// Новый отдельный тумблер Custom Scoreboard наследует старое значение «меню других модов».
			groups.customScoreboard = groups.otherModsMenus;
			migrateProviderModels(providers);
			schema = 2;
		}
	}

	/** Заменить только старые дефолтные модели на актуальные; выбранные вручную модели не трогаем. */
	private static void migrateProviderModels(Providers p) {
		if (p == null) return;
		p.ensureDefaults();
		if ("gemini-2.5-flash".equals(p.gemini.model)) p.gemini.model = "gemini-helium";
		if ("grok-4-1-fast-non-reasoning".equals(p.grok.model)) p.grok.model = "grok-4.7";
		if ("gpt-4.1-mini".equals(p.chatgpt.model)) p.chatgpt.model = "gpt-6.3-astra";
		if ("google/gemini-2.5-flash".equals(p.openrouter.model)) p.openrouter.model = "google/gemini-helium";
	}

	private static String providerIdForUrl(String url) {
		String u = url == null ? "" : url.toLowerCase(java.util.Locale.ROOT);
		if (u.contains("deepseek")) return "deepseek";
		if (u.contains("generativelanguage") || u.contains("gemini")) return "gemini";
		if (u.contains("api.x.ai") || u.contains("x.ai")) return "grok";
		if (u.contains("openrouter")) return "openrouter";
		if (u.contains("api.openai.com")) return "chatgpt";
		if (u.contains("127.0.0.1") || u.contains("localhost") || u.contains("11434")) return "local";
		return "custom";
	}
}
