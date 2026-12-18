package ru.skytranslate.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigMigrationTest {
	@Test
	void freshDefaultsMatchNewDesign(@TempDir Path dir) {
		ConfigManager m = new ConfigManager(dir);
		Config c = m.load();
		assertEquals(2, c.schema);
		assertFalse(c.llmEnabled, "нейросетевой перевод по умолчанию выключен");
		assertEquals("gemini", c.providers.active, "по умолчанию выбран Gemini");
		assertEquals("https://generativelanguage.googleapis.com/v1beta/openai", c.providers.gemini.baseUrl);
		assertEquals("gemini-helium", c.providers.gemini.model);
		assertEquals("grok-4.7", c.providers.grok.model);
		assertEquals("gpt-6.3-astra", c.providers.chatgpt.model);
		assertEquals("google/gemini-helium", c.providers.openrouter.model);
		assertEquals("http://127.0.0.1:11434/v1", c.providers.local.baseUrl);
		assertEquals("qwen3.5:9b", c.providers.local.model);
		assertEquals(0, c.provider.dailyRequests, "лимит запросов по умолчанию отсутствует");
		assertEquals(0, c.provider.dailyTokens, "лимит токенов по умолчанию отсутствует");
		assertTrue(c.groups.itemNames && c.groups.itemStats && c.groups.itemLore && c.groups.abilities);
		assertFalse(c.groups.playerMessages, "сообщения игроков по умолчанию не переводятся");
		assertTrue(c.groups.otherModsMenus && c.groups.customScoreboard && c.groups.containerTitles && c.groups.bossBar && c.groups.signs && c.groups.locations);
		assertEquals(-1, c.keys.originalKey, "Alt — клавиша показа оригинала по умолчанию");
		assertEquals("https://api.deepseek.com", c.providers.deepseek.baseUrl);
		assertEquals("deepseek-flash", c.providers.deepseek.model);
		assertTrue(Files.exists(dir.resolve("config.json")));
	}

	@Test
	void oldConfigMigratesProviderGroupsAndRemovedSwitches(@TempDir Path dir) throws Exception {
		String old = """
				{
				  "enabled": false,
				  "translateEverywhere": true,
				  "showOriginalOnAlt": false,
				  "llmEnabled": true,
				  "forceLlmEverything": true,
				  "collectMissing": false,
				  "showReview": true,
				  "provider": {
				    "baseUrl": "https://api.deepseek.com",
				    "apiKey": "sk-legacy-test",
				    "model": "deepseek-flash",
				    "temperature": 0.3,
				    "maxTokens": 1200,
				    "timeoutSeconds": 40,
				    "dailyRequests": 500,
				    "dailyTokens": 2000000
				  },
				  "groups": { "itemNames": true, "itemLore": true, "npcDialogue": true, "systemMessages": true },
				  "surfaces": { "menus": false, "bossBar": false, "signs": false, "entityNames": true },
				  "chat": { "playerMode": "HOVER", "contextLines": 8 },
				  "update": { "autoUpdate": true, "intervalHours": 12, "repo": "ukimaka/SkyTranslate-data" }
				}
				""";
		Files.writeString(dir.resolve("config.json"), old, StandardCharsets.UTF_8);
		ConfigManager m = new ConfigManager(dir);
		Config c = m.load();
		assertEquals(2, c.schema);
		assertEquals("deepseek", c.providers.active, "старый DeepSeek-провайдер становится активным");
		assertEquals("https://api.deepseek.com", c.providers.deepseek.baseUrl);
		assertEquals("deepseek-flash", c.providers.deepseek.model);
		assertEquals("sk-legacy-test", c.providers.deepseek.apiKey);
		assertEquals("", c.provider.apiKey, "старое поле ключа очищается после переноса");
		assertEquals(0, c.provider.dailyRequests);
		assertEquals(0, c.provider.dailyTokens);
		assertEquals(0.3, c.provider.temperature, 1e-9);
		assertFalse(c.translateEverywhere, "переводить везде больше нельзя — удалённая настройка сбрасывается");
		assertTrue(c.showOriginalOnAlt);
		assertTrue(c.forceLlmEverything == false, "старый forceLlmEverything больше не действует");
		assertTrue(c.collectMissing);
		assertFalse(c.llmEnabled, "в alpha.8 нейросетевой перевод по умолчанию выключен даже при старом llmEnabled=true");
		assertFalse(c.groups.containerTitles, "выключенные старые «Меню» переносятся в названия контейнеров");
		assertFalse(c.groups.bossBar);
		assertFalse(c.groups.signs);
		assertTrue(c.groups.playerMessages, "старый режим HOVER включал сообщения игроков");
		assertFalse(c.enabled);
		assertTrue(c.showReview);
		// Файл перезаписан уже в новой схеме.
		String saved = Files.readString(dir.resolve("config.json"), StandardCharsets.UTF_8);
		assertTrue(saved.contains("\"schema\": 2"));
		assertTrue(saved.contains("\"providers\""));
	}

	@Test
	void oldAlpha11ConfigMigratesCustomScoreboardAndOldModels(@TempDir Path dir) throws Exception {
		String old = """
				{
				  "schema": 1,
				  "llmEnabled": true,
				  "providers": {
				    "active": "gemini",
				    "gemini": {"baseUrl": "https://generativelanguage.googleapis.com/v1beta/openai", "model": "gemini-2.5-flash", "apiKey": "g"},
				    "grok": {"baseUrl": "https://api.x.ai/v1", "model": "grok-4-1-fast-non-reasoning", "apiKey": ""},
				    "chatgpt": {"baseUrl": "https://api.openai.com/v1", "model": "gpt-4.1-mini", "apiKey": ""},
				    "deepseek": {"baseUrl": "https://api.deepseek.com", "model": "deepseek-flash", "apiKey": "d"},
				    "openrouter": {"baseUrl": "https://openrouter.ai/api/v1", "model": "google/gemini-2.5-flash", "apiKey": ""},
				    "custom": {"baseUrl": "", "model": "", "apiKey": ""}
				  },
				  "groups": {"otherModsMenus": false, "customScoreboard": true, "playerMessages": false}
				}
				""";
		Files.writeString(dir.resolve("config.json"), old, StandardCharsets.UTF_8);
		Config c = new ConfigManager(dir).load();
		assertEquals(2, c.schema);
		assertEquals("gemini-helium", c.providers.gemini.model);
		assertEquals("grok-4.7", c.providers.grok.model);
		assertEquals("gpt-6.3-astra", c.providers.chatgpt.model);
		assertEquals("google/gemini-helium", c.providers.openrouter.model);
		assertEquals("g", c.providers.gemini.apiKey, "ключи сохраняются");
		assertFalse(c.groups.customScoreboard, "новый тумблер наследует старое «меню других модов»");
		assertTrue(c.llmEnabled, "пользовательский тумблер нейросети сохраняется");
		assertEquals("http://127.0.0.1:11434/v1", c.providers.local.baseUrl, "локальный провайдер появляется с дефолтами");
	}

	@Test
	void customModelsAreNotOverwrittenByMigration(@TempDir Path dir) throws Exception {
		String old = """
				{"schema": 1, "providers": {"active": "deepseek",
				  "gemini": {"baseUrl": "https://generativelanguage.googleapis.com/v1beta/openai", "model": "gemini-2.5-flash", "apiKey": "g"},
				  "grok": {"baseUrl": "https://api.x.ai/v1", "model": "my-grok", "apiKey": ""},
				  "chatgpt": {"baseUrl": "https://api.openai.com/v1", "model": "my-gpt", "apiKey": ""},
				  "deepseek": {"baseUrl": "https://api.deepseek.com", "model": "deepseek-flash", "apiKey": "d"},
				  "openrouter": {"baseUrl": "https://openrouter.ai/api/v1", "model": "my/router-model", "apiKey": ""}},
				  "groups": {"otherModsMenus": true}}
				""";
		Files.writeString(dir.resolve("config.json"), old, StandardCharsets.UTF_8);
		Config c = new ConfigManager(dir).load();
		assertEquals("gemini-helium", c.providers.gemini.model, "старый дефолт обновляется");
		assertEquals("my-grok", c.providers.grok.model, "пользовательская модель сохраняется");
		assertEquals("my-gpt", c.providers.chatgpt.model, "пользовательская модель сохраняется");
		assertEquals("my/router-model", c.providers.openrouter.model, "пользовательская модель сохраняется");
		assertTrue(c.groups.customScoreboard);
	}

	@Test
	void newConfigIgnoresRemovedForceSwitch(@TempDir Path dir) {
		Config c = new Config();
		assertFalse(c.llmEnabled);
		assertFalse(c.forceLlmEverything);
		assertFalse(c.translateEverywhere);
		assertTrue(c.groups.vanillaNames, "старое поле остаётся для чтения, но переключателя в UI нет");
	}
}
