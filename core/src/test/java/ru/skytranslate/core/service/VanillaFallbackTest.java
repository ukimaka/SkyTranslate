package ru.skytranslate.core.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.skytranslate.core.cache.TranslationStore;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.llm.LlmClient;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class VanillaFallbackTest {
	@Test
	void vanillaNamesAreUsedWithoutManualBaseAndNoToggle(@TempDir Path dir) throws Exception {
		BaseData b = new BaseData();
		b.vanillaNames.put("diamond sword", "Алмазный меч");
		b.vanillaNames.put("cobblestone", "Булыжник");
		b.vanillaNames.put("zombie", "Зомби");
		b.vanillaNames.put("night vision", "Ночное зрение");
		Config cfg = new Config();
		TranslationStore store = null;
		TranslationService svc = null;
		try {
			store = new TranslationStore(dir.resolve("v.db"), dir.resolve("native"));
			svc = new TranslationService(b, store, cfg, new LlmClient(cfg, () -> ""));
			var r = svc.translate(TranslationKind.ITEM_NAME, "Diamond Sword");
			assertEquals("Алмазный меч", r.text());
			assertEquals(TranslationService.Origin.BASE, r.origin());
			var m = svc.translate(TranslationKind.MOB_NAME, "Zombie");
			assertEquals("Зомби", m.text());
			assertEquals(TranslationService.Origin.BASE, m.origin());
			// Эффекты (список эффектов в инвентаре) — тоже из ru_ru, без LLM.
			var e = svc.translate(TranslationKind.UI, "Night Vision");
			assertEquals("Ночное зрение", e.text());
			assertEquals(TranslationService.Origin.BASE, e.origin());
			// Отдельного переключателя «Ванильные названия» больше нет: fallback работает всегда,
			// пока не выключена группа предметов.
			cfg.groups.vanillaNames = false;
			var still = svc.translate(TranslationKind.ITEM_NAME, "Cobblestone");
			assertEquals("Булыжник", still.text(), "старое поле vanillaNames игнорируется");
			assertEquals(TranslationService.Origin.BASE, still.origin());
			// Выключенная группа предметов отключает и ванильный fallback.
			cfg.groups.itemNames = false;
			var off = svc.translate(TranslationKind.ITEM_NAME, "Cobblestone");
			assertEquals("Cobblestone", off.text());
			assertEquals(TranslationService.Origin.ORIGINAL, off.origin());
			cfg.groups.itemNames = true;
			// Ручное название приоритетнее ванильного.
			b.pretranslatedExact.put("diamond sword", "Тестовый меч");
			b.pretranslatedTerms = java.util.List.of(java.util.Map.entry("diamond sword", "Тестовый меч"));
			var manual = svc.translate(TranslationKind.ITEM_NAME, "Diamond Sword");
			assertEquals("Тестовый меч", manual.text());
			assertEquals(TranslationService.Origin.BASE, manual.origin());
		} finally {
			if (svc != null) svc.close();
			if (store != null) store.close();
		}
	}
}
