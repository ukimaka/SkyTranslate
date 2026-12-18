package ru.skytranslate.mc;

import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;
import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.cache.TranslationStore;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.config.ConfigManager;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.llm.LlmClient;
import ru.skytranslate.core.prompt.LlmPrompt;
import ru.skytranslate.mixin.KeyMappingAccessor;
import ru.skytranslate.core.service.TranslationService;
import ru.skytranslate.core.update.DataUpdater;
import ru.skytranslate.core.wiki.WikiClient;

import java.nio.file.Files;
import java.util.Map;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Consumer;

/** Точка сборки клиентской части: конфиг, база, кэш, LLM, хуки. */
public final class SkyTranslateClient {
	private static SkyTranslateClient INSTANCE;

	private final Path gameDir;
	private final Path configDir;
	private ConfigManager configManager;
	private Config config;
	private Path cacheDir;
	private BaseData base;
	private TranslationStore store;
	private TranslationService service;
	private ChatManager chat;
	private KeyMapping menuKey;
	private KeyMapping deepKey;
	private WikiClient wiki;
	private Map<String, String> vanillaNames = Map.of();
	private String initError = "";
	private boolean initialized = false;
	/** Только для автотестов: считать окружение Hypixel-сервером без запуска игры. */
	private boolean testActive = false;
	private volatile int pendingOpenConfig = -1;
	private volatile String updateStatus = "";
	private final Object updateLock = new Object();
	private final Map<String, String> providerChecks = new java.util.concurrent.ConcurrentHashMap<>();

	private SkyTranslateClient(Path gameDir) {
		this.gameDir = gameDir;
		this.configDir = gameDir.resolve("config").resolve("skytranslate");
		this.cacheDir = gameDir.resolve(CachePaths.CACHE_DIR_NAME);
	}

	public static synchronized SkyTranslateClient init() {
		if (INSTANCE != null) return INSTANCE;
		Path gameDir = FabricLoader.getInstance().getGameDir();
		SkyTranslateClient c = new SkyTranslateClient(gameDir);
		try {
			c.boot();
		} catch (Throwable t) {
			c.initError = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
			SkyTranslateMod.LOGGER.error("SkyTranslate init failed: {}", c.initError, t);
		}
		INSTANCE = c;
		return c;
	}

	public static SkyTranslateClient instance() { return INSTANCE; }

	private void boot() throws Exception {
		configManager = new ConfigManager(configDir);
		config = configManager.load();
		reloadRuntimePrompt();
		DataResources.Loaded loaded = DataResources.load(configDir);
		base = loaded.data();
		SkyTranslateMod.LOGGER.info("Loaded base {} ({} items by name, {} abilities, {} stats, {} glossary)",
				base.dataVersion, base.itemsByName.size(), base.abilities.size(), base.stats.size(), base.glossary.size());
		// Кэш/БД/экспорт/дампы живут в skytranslate-cache; старая папка skytranslate мигрирует автоматически.
		cacheDir = CachePaths.resolve(gameDir);
		store = new TranslationStore(cacheDir.resolve("skytranslate.db"), cacheDir.resolve("native"));
		base.applyUserGlossary(store.userGlossaryAll());
		loadVanillaNames();
		LlmClient llm = new LlmClient(config, configManager::resolveApiKey);
		service = new TranslationService(base, store, config, llm);
		chat = new ChatManager(this);
		service.setListener(chat::onEvent);
		wiki = new WikiClient(config, store);
		initializeHooks();
		initialized = true;
		startAutoUpdater();
	}

	private void initializeHooks() {
		// Тултипы переводит ItemStackTooltipMixin (priority 1500) — после Fabric ItemTooltipCallback и SkyHanni,
		// чтобы сохранять золотые названия зачарований и другие стили, которые выставляют моды.
		ClientReceiveMessageEvents.MODIFY_GAME.register((message, overlay) -> {
			try {
				return chat == null ? message : chat.onMessage(message, overlay);
			} catch (Throwable t) {
				SkyTranslateMod.LOGGER.warn("Chat hook failed: {}", t.toString());
				return message;
			}
		});
		menuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.skytranslate.menu", InputConstants.KEY_F8, KeyMapping.Category.MISC));
		deepKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.skytranslate.deep", InputConstants.KEY_H, KeyMapping.Category.MISC));
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> SkyTranslateCommand.register(dispatcher, this));
		ModUpdateNotifier.register(this);
		// Ресурсы (языковые файлы) доступны только после reload ResourceManager; boot() происходит раньше.
		ClientLifecycleEvents.CLIENT_STARTED.register(mc -> loadVanillaNames());
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (!initialized) return;
			try {
				// Клики клавиш всегда «съедаем», но действия выполняем только вне открытых экранов:
				// иначе переназначение F8/H в настройках тут же переоткрывало бы меню/глубокий перевод.
				boolean menuClicked = menuKey != null && menuKey.consumeClick();
				boolean deepClicked = deepKey != null && deepKey.consumeClick();
				boolean noScreen = mc.gui == null || mc.gui.screen() == null;
				if (menuClicked && noScreen) openConfig();
				if (pendingOpenConfig >= 0) {
					int cat = pendingOpenConfig;
					pendingOpenConfig = -1;
					openConfig(cat);
				}
				if (chat != null) chat.tick();
				// H в мире/без экрана — через KeyMapping; в экранах контейнеров — через ScreenKeyboardEvents ниже.
				if (deepClicked && noScreen) tryDeepTranslate(mc);
			} catch (Throwable t) {
				SkyTranslateMod.LOGGER.warn("Tick hook failed: {}", t.toString());
			}
		});
		// H в экранах контейнеров (тултип предмета внутри инвентаря/сундука); в чате H не перехватываем, чтобы не мешать вводу.
		ScreenEvents.AFTER_INIT.register((mc, screen, scaledWidth, scaledHeight) -> {
			if (screen instanceof ChatScreen) {
				// Alt+H в открытом чате: глубокий перевод наведённой строки. H без Alt не трогаем, чтобы не мешать вводу.
				ScreenKeyboardEvents.allowKeyPress(screen).register((s, event) -> {
					try {
						if (event.key() != deepKeyCode() || !AltState.down()) return true;
						if (mc == null || mc.gui.screen() != s) return true;
						var win = mc.getWindow();
						double mx = mc.mouseHandler.getScaledXPos(win);
						double my = mc.mouseHandler.getScaledYPos(win);
						String line = ChatHoverCapture.hoveredLine(mc, mx, my);
						if (line == null || line.isBlank()) return true;
						mc.execute(() -> {
							if (mc.gui.screen() == s) mc.setScreenAndShow(new DeepTranslateScreen(this, HoverCapture.chatLine(line)));
						});
						return false; // не даём ввести букву
					} catch (Throwable t) {
						SkyTranslateMod.LOGGER.warn("Chat deep key hook failed: {}", t.toString());
						return true;
					}
				});
				return;
			}
			if (!(screen instanceof AbstractContainerScreen<?>)) return;
			ScreenKeyboardEvents.afterKeyPress(screen).register((s, event) -> {
				try {
					if (event.key() != deepKeyCode() || AltState.down()) return;
					var focused = s.getFocused();
					if (focused instanceof EditBox || focused instanceof MultiLineEditBox) return;
					if (mc != null && mc.gui.screen() == s) tryDeepTranslate(mc);
				} catch (Throwable t) {
					SkyTranslateMod.LOGGER.warn("Deep key hook failed: {}", t.toString());
				}
			});
		});
		SkyTranslateMod.LOGGER.info("SkyTranslate hooks registered");
	}

	// ---- Клавиши настроек (Основное → Клавиши) ----

	public int menuKeyCode() {
		return keyCode(menuKey, InputConstants.KEY_F8);
	}

	public void setMenuKeyCode(int code) {
		applyKeyCode(menuKey, code);
	}

	public void resetMenuKey() {
		applyKeyCode(menuKey, InputConstants.KEY_F8);
	}

	public int deepKeyCode() {
		return keyCode(deepKey, InputConstants.KEY_H);
	}

	public void setDeepKeyCode(int code) {
		applyKeyCode(deepKey, code);
	}

	public void resetDeepKey() {
		applyKeyCode(deepKey, InputConstants.KEY_H);
	}

	private static int keyCode(KeyMapping km, int def) {
		try {
			if (km == null) return def;
			InputConstants.Key k = ((KeyMappingAccessor) km).skytranslate$getKey();
			return k == null ? def : k.getValue();
		} catch (Throwable ignored) {
			return def;
		}
	}

	private static void applyKeyCode(KeyMapping km, int code) {
		try {
			if (km == null) return;
			InputConstants.Key key = code < 0 ? InputConstants.UNKNOWN : InputConstants.Type.KEYBOARD.getOrCreate(code);
			((KeyMappingAccessor) km).skytranslate$setKey(key);
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.options != null) mc.options.save();
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Keybind update failed: {}", t.toString());
		}
	}

	/** Клавиша показа оригинала: -1 Alt, -2 не задана, иначе код клавиатуры. */
	public int originalKeyCode() {
		try {
			if (config != null && config.keys != null) return config.keys.originalKey;
		} catch (Throwable ignored) { }
		return -1;
	}

	public void setOriginalKeyCode(int code) {
		if (config == null) return;
		if (config.keys == null) config.keys = new Config.Keys();
		config.keys.originalKey = code;
		if (configManager != null) configManager.save();
	}

	public void resetOriginalKey() {
		setOriginalKeyCode(-1);
	}

	// ---- Провайдеры нейросети (вкладка «Нейросеть») ----

	/** Есть ли сохранённый/подставленный ключ у провайдера (для подсказки поля ключа). */
	public boolean providerHasKey(String providerId) {
		try {
			if ("local".equals(providerId)) return true;
			return configManager != null && configManager.hasApiKey(providerId);
		} catch (Throwable ignored) {
			return false;
		}
	}

	/** Локальному провайдеру (Ollama/LM Studio/llama.cpp) ключ не нужен. */
	private boolean providerIsLocal(String providerId, Config.ProviderPreset p) {
		return "local".equals(providerId) || (p != null && LlmClient.isLocal(p));
	}

	/** Строка статуса для карточки провайдера. */
	public String providerStatus(String providerId) {
		try {
			Config.ProviderPreset p = config == null ? null : config.preset(providerId);
			boolean local = providerIsLocal(providerId, p);
			String key = configManager == null ? "" : configManager.resolveApiKey(providerId);
			if (!local && (key == null || key.isBlank())) return "Ключ не задан";
			boolean active = config != null && config.providers != null && providerId != null && providerId.equals(config.providers.active);
			if (!active) return local ? "Локальный сервер" : "Ключ сохранён";
			String check = providerChecks.get(providerId);
			if (check != null && !check.isBlank()) return check;
			return service != null ? service.statusSummary() : (local ? "Готов к проверке" : "Ключ сохранён");
		} catch (Throwable t) {
			return "Ключ не задан";
		}
	}

	/**
	 * Проверить подключение выбранного провайдера в фоне (кнопка «Проверить подключение»).
	 * Использует текущие значения cfg.providers.<id> (адрес/модель) и сохранённый/подставленный ключ.
	 */
	public void checkProvider(String providerId, Consumer<String> callback) {
		Config.ProviderPreset p = config == null ? null : config.preset(providerId);
		Config.ProviderPreset copy = p == null ? new Config.ProviderPreset("", "", "") : new Config.ProviderPreset(p.baseUrl, p.model, p.apiKey);
		boolean local = providerIsLocal(providerId, copy);
		String key = configManager == null ? "" : configManager.resolveApiKey(providerId);
		if (!local && (key == null || key.isBlank())) {
			String msg = "Ключ API не задан";
			providerChecks.put(providerId == null ? "" : providerId, msg);
			if (callback != null) callback.accept(msg);
			return;
		}
		Thread t = new Thread(() -> {
			String res;
			try {
				res = service != null && service.llm() != null ? service.llm().checkConnection(copy, key) : "Сервис перевода ещё не готов";
			} catch (Throwable e) {
				res = "Нет связи: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
			}
			if (providerId != null) providerChecks.put(providerId, res);
			final String out = res;
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) mc.execute(() -> { if (callback != null) callback.accept(out); });
			else if (callback != null) callback.accept(out);
		}, "SkyTranslate-check-" + providerId);
		t.setDaemon(true);
		t.start();
	}

	private void tryDeepTranslate(Minecraft mc) {
		if (mc == null || !config.enabled || !config.llmEnabled || !active()) return;
		Screen screen = mc.gui.screen();
		if (screen != null) {
			if (!(screen instanceof AbstractContainerScreen<?>)) return;
			var focused = screen.getFocused();
			if (focused instanceof EditBox || focused instanceof MultiLineEditBox) return;
		}
		HoverCapture.Capture cap = HoverCapture.fresh(2500L);
		if (cap == null) return;
		mc.setScreenAndShow(new DeepTranslateScreen(this, cap));
	}

	public void openConfig() { openConfig(0); }

	/** Открыть настройки из команды: чат закрывается после ввода команды, поэтому открываем на следующем тике. */
	public void requestOpenConfig(int category) {
		this.pendingOpenConfig = Math.max(0, category);
	}

	public void openConfig(int category) {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) mc.setScreenAndShow(new ConfigScreen(this, category));
	}

	/** Перечитать базу (jar + config/skytranslate/base + config/skytranslate/data) без перезапуска. */
	public void reloadBase() throws Exception {
		DataResources.Loaded loaded = DataResources.load(configDir);
		this.base = loaded.data();
		if (this.store != null) this.base.applyUserGlossary(this.store.userGlossaryAll());
		loadVanillaNames();
		if (this.service != null) this.service.reloadBase(this.base);
		reloadRuntimePrompt();
	}

	/** Загрузить ванильные названия из языковых файлов игры и применить к текущей базе. */
	private void loadVanillaNames() {
		try {
			Map<String, String> loaded = VanillaNames.load();
			if (!loaded.isEmpty()) vanillaNames = loaded;
			if (this.base != null) {
				this.base.vanillaNames.clear();
				this.base.vanillaNames.putAll(vanillaNames);
			}
			SkyTranslateMod.LOGGER.info("Loaded {} vanilla names ({} -> {})", vanillaNames.size(), "en_us", "ru_ru");
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Vanilla names apply failed: {}", t.toString());
		}
	}

	/** Перечитать пользовательский стиль config/skytranslate/agents.md. */
	public void reloadRuntimePrompt() {
		try {
			Path f = configDir.resolve("agents.md");
			if (Files.isRegularFile(f)) {
				String s = Files.readString(f, java.nio.charset.StandardCharsets.UTF_8);
				if (s.length() > 12000) s = s.substring(0, 12000);
				LlmPrompt.setRuntimeStyle(s);
				SkyTranslateMod.LOGGER.info("Loaded runtime style agents.md ({} chars)", s.length());
			} else {
				LlmPrompt.setRuntimeStyle("");
			}
		} catch (Throwable t) {
			LlmPrompt.setRuntimeStyle("");
			SkyTranslateMod.LOGGER.warn("agents.md not loaded: {}", t.toString());
		}
	}

	/** Проверить data-релиз и применить обновление. Блокирующий; вызывать из фонового потока. */
	public DataUpdater.Outcome checkUpdatesNow(boolean manual) {
		synchronized (updateLock) {
			if (manual) updateStatus = "Проверяю обновления…";
			try {
				DataUpdater updater = new DataUpdater(config, configDir, base == null ? "0" : base.dataVersion);
				// Ручной режим (кнопка «Обновить базу переводов») скачивает свежий data-релиз с GitHub
				// даже если версия та же; автообновление — только когда вышла новая версия.
				DataUpdater.Outcome o = updater.checkAndUpdate(manual);
				if (o.updated() && o.base() != null) {
					this.base = o.base();
					if (this.service != null) this.service.reloadBase(this.base);
					config.update.installedVersion = o.version() == null ? "" : o.version();
					reloadRuntimePrompt();
					SkyTranslateMod.LOGGER.info("Data base updated to {} ({} items)", base.dataVersion, base.itemsByName.size());
				}
				updateStatus = o.message();
				if (configManager != null) configManager.save();
				SkyTranslateMod.LOGGER.info("Data update check: {}", o.message());
				return o;
			} catch (Throwable t) {
				updateStatus = "Ошибка обновления: " + t;
				SkyTranslateMod.LOGGER.warn("Data update failed: {}", t.toString());
				return new DataUpdater.Outcome(false, false, updateStatus, null, base == null ? "0" : base.dataVersion, null);
			}
		}
	}

	private void startAutoUpdater() {
		Thread t = new Thread(() -> {
			try { Thread.sleep(4_000L); } catch (InterruptedException e) { return; }
			if (config.update.autoUpdate) checkUpdatesNow(false);
			while (!Thread.currentThread().isInterrupted()) {
				try { Thread.sleep(30L * 60L * 1000L); } catch (InterruptedException e) { return; }
				try {
					if (!config.update.autoUpdate) continue;
					long interval = Math.max(1, config.update.intervalHours) * 3600L;
					long now = System.currentTimeMillis() / 1000L;
					if (now - config.update.lastCheckEpoch >= interval) checkUpdatesNow(false);
				} catch (Throwable ignored) { }
			}
		}, "SkyTranslate-data-updater");
		t.setDaemon(true);
		t.start();
	}

	/** Сбросить настройки к значениям по умолчанию; ключи API, кэш, база, глоссарий и заметки об обновлении сохраняются. */
	public void resetConfigToDefaults() {
		try {
			Config old = config;
			Config d = new Config();
			d.schema = 1;
			// Ключи всех провайдеров и выбранный провайдер не сбрасываем — пользователю не придётся вставлять ключ заново.
			if (old != null && old.providers != null) {
				old.providers.ensureDefaults();
				d.providers.ensureDefaults();
				d.providers.active = old.providers.active == null ? d.providers.active : old.providers.active;
				for (String id : new String[]{"gemini", "grok", "chatgpt", "deepseek", "openrouter", "custom"}) {
					Config.ProviderPreset op = old.providers.byId(id);
					Config.ProviderPreset dp = d.providers.byId(id);
					if (op != null && dp != null) dp.apiKey = op.apiKey == null ? "" : op.apiKey;
				}
			}
			if (old != null && old.update != null) {
				d.update.lastCheckEpoch = old.update.lastCheckEpoch;
				d.update.installedVersion = old.update.installedVersion;
			}
			config.schema = 1;
			config.enabled = d.enabled;
			config.safeMode = d.safeMode;
			config.translateEverywhere = false;
			config.showOriginalOnAlt = true;
			config.llmEnabled = d.llmEnabled;
			config.forceLlmEverything = false;
			config.showReview = d.showReview;
			config.collectMissing = true;
			config.debug = d.debug;
			config.groups = d.groups;
			config.surfaces = d.surfaces;
			config.chat = d.chat;
			config.provider = d.provider;
			config.providers = d.providers;
			config.update = d.update;
			config.limits = d.limits;
			config.wiki = d.wiki;
			config.keys = d.keys;
			resetMenuKey();
			resetDeepKey();
			if (configManager != null) configManager.save();
			SkyTranslateMod.LOGGER.info("Config reset to defaults (api keys preserved)");
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Config reset failed: {}", t.toString());
		}
	}

	public String updateStatus() { return updateStatus; }

	public boolean ready() { return initialized && service != null && chat != null; }

	/** Мод работает только на серверах Hypixel (переключателя «Переводить везде» больше нет). */
	public boolean active() {
		if (testActive) return true;
		if (config == null) return false;
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null) return false;
			return isHypixelServer(mc.getCurrentServer());
		} catch (Throwable ignored) { }
		return false;
	}

	public static boolean isHypixelServer(ServerData sd) {
		return sd != null && sd.ip != null && sd.ip.toLowerCase(Locale.ROOT).contains("hypixel");
	}

	public Config config() { return config; }
	public ConfigManager configManager() { return configManager; }
	public BaseData base() { return base; }
	public TranslationService service() { return service; }
	public TranslationStore store() { return store; }
	public ChatManager chat() { return chat; }
	public WikiClient wiki() { return wiki; }
	public Path gameDir() { return gameDir; }
	public Path configDir() { return configDir; }
	/** Папка кэша, экспорта и дампов: <gameDir>/skytranslate-cache (старая skytranslate мигрируется). */
	public Path cacheDir() { return cacheDir == null ? CachePaths.resolve(gameDir) : cacheDir; }
	public String initError() { return initError; }
	public boolean initialized() { return initialized; }

	/** Тестовый шов: включить «активное» окружение без запуска Minecraft. */
	void setTestActive(boolean value) { this.testActive = value; }
}
