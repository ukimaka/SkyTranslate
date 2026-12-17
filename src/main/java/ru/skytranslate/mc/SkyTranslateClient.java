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

/** Точка сборки клиентской части: конфиг, база, кэш, LLM, хуки. */
public final class SkyTranslateClient {
	private static SkyTranslateClient INSTANCE;

	private final Path gameDir;
	private final Path configDir;
	private ConfigManager configManager;
	private Config config;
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
	private volatile int pendingOpenConfig = -1;
	private volatile String updateStatus = "";
	private final Object updateLock = new Object();

	private SkyTranslateClient(Path gameDir) {
		this.gameDir = gameDir;
		this.configDir = gameDir.resolve("config").resolve("skytranslate");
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
		Path modDir = gameDir.resolve("skytranslate");
		store = new TranslationStore(modDir.resolve("skytranslate.db"), modDir.resolve("native"));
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
		// Ресурсы (языковые файлы) доступны только после reload ResourceManager; boot() происходит раньше.
		ClientLifecycleEvents.CLIENT_STARTED.register(mc -> loadVanillaNames());
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (!initialized) return;
			try {
				if (menuKey != null && menuKey.consumeClick()) openConfig();
				if (pendingOpenConfig >= 0) {
					int cat = pendingOpenConfig;
					pendingOpenConfig = -1;
					openConfig(cat);
				}
				if (chat != null) chat.tick();
				// H в мире/без экрана — через KeyMapping; в экранах контейнеров — через ScreenKeyboardEvents ниже.
				if (deepKey != null && deepKey.consumeClick()) tryDeepTranslate(mc);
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

	private int deepKeyCode() {
		try {
			InputConstants.Key k = ((KeyMappingAccessor) deepKey).skytranslate$getKey();
			return k == null ? InputConstants.KEY_H : k.getValue();
		} catch (Throwable ignored) {
			return InputConstants.KEY_H;
		}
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
				DataUpdater.Outcome o = updater.checkAndUpdate();
				if (o.updated() && o.base() != null) {
					this.base = o.base();
					if (this.service != null) this.service.reloadBase(this.base);
					config.update.installedVersion = o.version() == null ? "" : o.version();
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

	/** Сбросить настройки к значениям по умолчанию; API-ключ, кэш, база, глоссарий и заметки об обновлении сохраняются. */
	public void resetConfigToDefaults() {
		try {
			Config d = new Config();
			d.provider.apiKey = config.provider.apiKey;
			d.update.lastCheckEpoch = config.update.lastCheckEpoch;
			d.update.installedVersion = config.update.installedVersion;
			config.enabled = d.enabled;
			config.safeMode = d.safeMode;
			config.translateEverywhere = d.translateEverywhere;
			config.showOriginalOnAlt = d.showOriginalOnAlt;
			config.llmEnabled = d.llmEnabled;
			config.forceLlmEverything = d.forceLlmEverything;
			config.showReview = d.showReview;
			config.collectMissing = d.collectMissing;
			config.debug = d.debug;
			config.groups = d.groups;
			config.surfaces = d.surfaces;
			config.chat = d.chat;
			config.provider = d.provider;
			config.update = d.update;
			config.limits = d.limits;
			config.wiki = d.wiki;
			if (configManager != null) configManager.save();
			SkyTranslateMod.LOGGER.info("Config reset to defaults (api key preserved)");
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Config reset failed: {}", t.toString());
		}
	}

	public String updateStatus() { return updateStatus; }

	public boolean ready() { return initialized && service != null && chat != null; }
	public boolean active() {
		if (config == null) return false;
		if (config.translateEverywhere) return true;
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null) return false;
			ServerData sd = mc.getCurrentServer();
			if (sd != null && sd.ip != null && sd.ip.toLowerCase(Locale.ROOT).contains("hypixel")) return true;
		} catch (Throwable ignored) { }
		return false;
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
	public String initError() { return initError; }
	public boolean initialized() { return initialized; }
}
