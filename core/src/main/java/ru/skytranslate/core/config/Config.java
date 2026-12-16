package ru.skytranslate.core.config;

/**
 * Пользовательские настройки SkyTranslate. Хранятся в config/skytranslate/config.json.
 * Поля намеренно простые: Gson сериализует их напрямую, а экран настроек меняет значения.
 */
public final class Config {
	public boolean enabled = true;
	public boolean safeMode = false;
	/** Переводить и вне SkyBlock (по умолчанию только на Hypixel SkyBlock). */
	public boolean translateEverywhere = false;
	/** Показывать оригинал при удержании Alt (tooltip'ы, чат-hover и быстрые поверхности). */
	public boolean showOriginalOnAlt = true;
	/** Разрешить LLM-fallback для строк, отсутствующих в ручной базе. */
	public boolean llmEnabled = true;
	/**
	 * «Переводить всё через LLM»: LLM переводит также KEEP/REVIEW и прочие не-ручные записи.
	 * Ручные переводы (MANUAL/TRANSLATED) не затрагиваются никогда.
	 */
	public boolean forceLlmEverything = false;
	/** Показывать непроверенные переводы (REVIEW). Пользователь просил скрывать по умолчанию. */
	public boolean showReview = false;
	/** Собирать встреченные строки без перевода для экспорта переводчику. */
	public boolean collectMissing = true;
	public boolean debug = false;

	public Groups groups = new Groups();
	public Surfaces surfaces = new Surfaces();
	public Chat chat = new Chat();
	public Provider provider = new Provider();
	public Update update = new Update();
	public Limits limits = new Limits();
	public Wiki wiki = new Wiki();

	public static final class Groups {
		public boolean itemNames = true;
		public boolean itemLore = true;
		public boolean abilities = true;
		public boolean abilityLore = true;
		public boolean enchantments = true;
		public boolean reforges = true;
		public boolean stats = true;
		public boolean skills = true;
		public boolean npcs = true;
		public boolean mobs = true;
		public boolean locations = true;
		public boolean rarities = true;
		public boolean ui = true;
		public boolean vanillaNames = true;
		public boolean npcDialogue = true;
		public boolean systemMessages = true;
	}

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
		/** OFF — не переводить игроков; ALL — заменять текст переводом; HOVER — оригинал остаётся, перевод показывается в hover. */
		public String playerMode = "OFF";
		public boolean hoverOriginal = true;
		public int contextLines = 3;
	}

	public static final class Provider {
		public String baseUrl = "https://api.deepseek.com";
		public String apiKey = "";
		public String model = "deepseek-flash";
		public double temperature = 0.2;
		public int maxTokens = 1500;
		public int timeoutSeconds = 45;
		public int dailyRequests = 500;
		public int dailyTokens = 2_000_000;
	}

	public static final class Update {
		public boolean autoUpdate = true;
		public int intervalHours = 24;
		public String repo = "ukimaka/SkyTranslate-data";
		public String apiBase = "https://api.github.com";
		public long lastCheckEpoch = 0L;
		public String installedVersion = "";
	}

	public static final class Wiki {
		/** Использовать вики сообщества как контекст (Deep translate; в будущем — RAG для описаний). */
		public boolean enabled = true;
		/** OFF | ON_DEMAND | AUTO | ALWAYS. Deep translate использует вики при любом режиме кроме OFF. */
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
}
