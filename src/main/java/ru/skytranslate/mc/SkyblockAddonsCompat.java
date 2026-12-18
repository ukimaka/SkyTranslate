package ru.skytranslate.mc;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.service.TranslationService;
import ru.skytranslate.core.text.TextNormalizer;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Совместимость с SkyblockAddons (SBA) в режиме Compact Tab List.
 *
 * <p>SBA сам рисует список игроков: читает подвал из PlayerTabOverlay, разбирает английские
 * секции (Active Effects, Cookie Buff и т.д.) регулярками и строит колонки. Если отдать ему
 * уже переведённый подвал, регулярки не срабатывают и третья колонка (Forges / Active Effects /
 * Cookie Buff) разъезжается. Поэтому при включённом Compact Tab List подвал остаётся английским
 * для парсера SBA, а переводятся готовые строки колонок перед отрисовкой: RenderColumn.getLines()
 * возвращает строки с переведённым текстом, getMaxWidth() — ширину по переведённому тексту.
 * Ники игроков (TabLine.type == PLAYER) не трогаются. Группа «Переводить меню других модов»
 * отключает совместимость.</p>
 */
public final class SkyblockAddonsCompat {
	private SkyblockAddonsCompat() {}

	private static volatile long lastCheck = 0L;
	private static volatile boolean cachedEnabled = false;

	// ---- Определение режима Compact Tab List ----

	/** Включён ли в SBA режим Compact Tab List (через рефлексию, без жёсткой зависимости). */
	public static boolean compactTabListEnabled() {
		long now = System.currentTimeMillis();
		if (now - lastCheck < 1000L) return cachedEnabled;
		lastCheck = now;
		try {
			if (!FabricLoader.getInstance().isModLoaded("skyblockaddons")) {
				cachedEnabled = false;
				return false;
			}
		} catch (Throwable ignored) { }
		try {
			Class<?> featureClass = Class.forName("com.fix3dll.skyblockaddons.core.feature.Feature");
			Field f = featureClass.getField("COMPACT_TAB_LIST");
			Object feature = f.get(null);
			Method m = feature.getClass().getMethod("isEnabled");
			cachedEnabled = Boolean.TRUE.equals(m.invoke(feature));
			return cachedEnabled;
		} catch (Throwable t) {
			// Запасной путь: читаем configurations.json SBA (features.COMPACT_TAB_LIST.value).
			try {
				Path file = FabricLoader.getInstance().getConfigDir().resolve("skyblockaddons").resolve("configurations.json");
				if (Files.isRegularFile(file)) {
					String json = Files.readString(file, StandardCharsets.UTF_8);
					JsonObject root = JsonParser.parseString(json).getAsJsonObject();
					if (root.has("features") && root.get("features").isJsonObject()) {
						JsonObject features = root.getAsJsonObject("features");
						if (features.has("COMPACT_TAB_LIST") && features.get("COMPACT_TAB_LIST").isJsonObject()) {
							JsonObject cl = features.getAsJsonObject("COMPACT_TAB_LIST");
							JsonElement v = cl.get("value");
							cachedEnabled = v != null && v.isJsonPrimitive() && v.getAsBoolean();
							return cachedEnabled;
						}
					}
				}
			} catch (Throwable ignored) { }
			cachedEnabled = false;
			return false;
		}
	}

	// ---- Кэш строк и колонок (getLines/getMaxWidth вызываются каждый кадр) ----

	private record LineLookup(String translated, boolean retry) { }
	private static final class CachedColumn {
		List<?> lines;
		int maxWidth;
		long expiresAt;
		int originalSize;
	}

	private static final Map<String, LineLookup> lineCache = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, LineLookup> eldest) { return size() > 512; }
	});
	private static final Map<String, Long> pendingUntil = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) { return size() > 512; }
	});
	private static final Map<Object, CachedColumn> columnCache = Collections.synchronizedMap(new WeakHashMap<>());

	private static final Field LINES_FIELD;
	private static final Method TEXT_METHOD, TYPE_METHOD, INDEX_METHOD, WIDTH_METHOD;

	static {
		Field lf = null;
		Method tm = null, tym = null, im = null, wm = null;
		try {
			Class<?> rc = Class.forName("com.fix3dll.skyblockaddons.features.tablist.RenderColumn");
			lf = rc.getDeclaredField("lines");
			lf.setAccessible(true);
			Class<?> tl = Class.forName("com.fix3dll.skyblockaddons.features.tablist.TabLine");
			tm = tl.getMethod("text");
			tym = tl.getMethod("type");
			im = tl.getMethod("vanillaIndex");
			wm = tl.getMethod("getWidth");
		} catch (Throwable ignored) { }
		LINES_FIELD = lf;
		TEXT_METHOD = tm;
		TYPE_METHOD = tym;
		INDEX_METHOD = im;
		WIDTH_METHOD = wm;
	}

	private static boolean allowed() {
		try {
			SkyTranslateClient c = SkyTranslateClient.instance();
			if (c == null || !c.ready() || !c.active() || c.config() == null || !c.config().enabled) return false;
			var cfg = c.config();
			if (cfg.groups == null || !cfg.groups.otherModsMenus) return false;
			if (AltState.down()) return false;
			return true;
		} catch (Throwable t) {
			return false;
		}
	}

	/**
	 * Переведённые строки колонки. Сначала одним пакетом переводятся все неизвестные строки
	 * колонки (экономия запросов), затем собираются новые TabLine с переведённым текстом.
	 * Пока перевод «ожидает», возвращаются оригинальные строки; пересборка раз в 250 мс.
	 */
	@SuppressWarnings("unchecked")
	public static List<?> translatedLines(Object column) {
		if (column == null || LINES_FIELD == null || TEXT_METHOD == null || TYPE_METHOD == null || INDEX_METHOD == null) return null;
		if (!allowed()) return null;
		try {
			List<?> original = (List<?>) LINES_FIELD.get(column);
			if (original == null) return null;
			long now = System.currentTimeMillis();
			CachedColumn cc = columnCache.get(column);
			if (cc != null && cc.lines != null && cc.originalSize == original.size() && now < cc.expiresAt) return cc.lines;

			// 1. Собираем строки и определяем, что нужно перевести/перепроверить.
			List<LineRef> refs = new ArrayList<>(original.size());
			Map<String, String> pendingTexts = new LinkedHashMap<>();
			for (Object line : original) {
				if (line == null) { refs.add(null); continue; }
				String type = String.valueOf(TYPE_METHOD.invoke(line));
				String text = (String) TEXT_METHOD.invoke(line);
				if (text == null || text.isBlank() || "PLAYER".equals(type)) {
					refs.add(new LineRef(line, type, text, null));
					continue;
				}
				String key = type + "\u0000" + text;
				LineRef ref = new LineRef(line, type, text, key);
				refs.add(ref);
				LineLookup cached = lineCache.get(key);
				// Не кэшируем «не переводить» навсегда: если строка впервые отрисована при выключенной
				// нейросети (или пока перевод ещё не пришёл), позже она должна быть запрошена снова.
				boolean need = cached == null
						|| (cached.translated() == null && now >= cachedAt(key));
				if (need && !pendingTexts.containsKey(key)) pendingTexts.put(key, text);
			}

			// 2. Один пакетный запрос на все неизвестные строки колонки.
			if (!pendingTexts.isEmpty()) {
				SkyTranslateClient c = SkyTranslateClient.instance();
				TranslationService svc = c == null ? null : c.service();
				if (svc != null) {
					List<TranslationService.Query> queries = new ArrayList<>(pendingTexts.size());
					List<String> keys = new ArrayList<>(pendingTexts.size());
					for (var e : pendingTexts.entrySet()) {
						String text = e.getValue();
						TranslationKind kind = TranslationKind.TAB;
						try {
							if (svc.base() != null && svc.base().isLocationLine(TextNormalizer.clean(text))) kind = TranslationKind.LOCATION;
						} catch (Throwable ignored) { }
						queries.add(new TranslationService.Query(kind, text));
						keys.add(e.getKey());
					}
					List<TranslationService.Result> results;
					try {
						results = svc.translateBatch(queries, "Hypixel SkyBlock tab list", "tab", null);
					} catch (Throwable t) {
						results = Collections.emptyList();
					}
					boolean canRetry = c.config() != null && c.config().llmEnabled;
					for (int i = 0; i < keys.size(); i++) {
						String key = keys.get(i);
						String src = pendingTexts.get(key);
						TranslationService.Result r = i < results.size() ? results.get(i) : null;
						String plainSrc = TextNormalizer.clean(src);
						if (r != null && !r.pending() && r.translated() && r.text() != null && !r.text().isBlank()
								&& !r.text().strip().equals(plainSrc)) {
							// Цвета/жирный/отступы берём из оригинала: LLM возвращает только текст,
							// а SBA рисует §-строку напрямую. Без пересборки перевод становился белым.
							String colored = rebuildTranslatedLegacy(src, r.text());
							if (colored != null && !colored.equals(src)) {
								lineCache.put(key, new LineLookup(colored, false));
								pendingUntil.remove(key);
							} else {
								lineCache.put(key, new LineLookup(null, canRetry && hasLatin(src)));
								pendingUntil.put(key, now + (canRetry ? 500L : 1500L));
							}
						} else {
							boolean pending = r != null && r.pending();
							boolean retry = canRetry && hasLatin(src);
							lineCache.put(key, new LineLookup(null, retry));
							// Даже при выключенной нейросети периодически проверяем снова: тумблер могли включить.
							pendingUntil.put(key, now + (pending ? 250L : (retry ? 500L : 1500L)));
						}
					}
				}
			}

			// 3. Собираем переведённые строки и считаем ширину колонки.
			List<Object> out = new ArrayList<>(refs.size());
			boolean retry = false;
			int maxW = 0;
			for (LineRef ref : refs) {
				if (ref == null) { out.add(null); continue; }
				Object use = ref.line;
				if (ref.key != null) {
					LineLookup lk = lineCache.get(ref.key);
					if (lk != null) {
						if (lk.translated() != null) {
							try {
								Object type = TYPE_METHOD.invoke(ref.line);
								int idx = INDEX_METHOD.invoke(ref.line) instanceof Integer i ? i : 0;
								Constructor<?> ctor = ref.line.getClass().getDeclaredConstructor(String.class, type.getClass(), int.class);
								ctor.setAccessible(true);
								use = ctor.newInstance(lk.translated(), type, idx);
							} catch (Throwable ignored) { use = ref.line; }
						} else if (lk.retry()) {
							retry = true;
						}
					}
				}
				out.add(use);
				try {
					int w = use != null && WIDTH_METHOD != null && WIDTH_METHOD.invoke(use) instanceof Integer i ? i : 0;
					if (w > maxW) maxW = w;
				} catch (Throwable ignored) { }
			}
			CachedColumn nc = new CachedColumn();
			nc.lines = out;
			nc.maxWidth = maxW;
			nc.originalSize = original.size();
			nc.expiresAt = now + (retry ? 250L : 5000L);
			columnCache.put(column, nc);
			return out;
		} catch (Throwable t) {
			return null;
		}
	}

	/** Максимальная ширина колонки по переведённым строкам (при Alt/выключенной совместимости — оригинал). */
	public static Integer translatedMaxWidth(Object column) {
		if (column == null || LINES_FIELD == null) return null;
		if (!allowed()) return null;
		try {
			List<?> original = (List<?>) LINES_FIELD.get(column);
			if (original == null) return null;
			translatedLines(column);
			CachedColumn cc = columnCache.get(column);
			if (cc != null && System.currentTimeMillis() < cc.expiresAt) return cc.maxWidth;
		} catch (Throwable ignored) { }
		return null;
	}

	private record LineRef(Object line, String type, String text, String key) { }

	private static long cachedAt(String key) {
		Long t = pendingUntil.get(key);
		return t == null ? 0L : t;
	}

	private static boolean hasLatin(String s) {
		if (s == null) return false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) return true;
		}
		return false;
	}

	/**
	 * Пересобрать перевод в legacy §-строку с цветами/стилями/отступами оригинала.
	 * LLM получает очищенный текст и возвращает только текст; SBA же рисует §-строку как есть.
	 */
	public static String rebuildTranslatedLegacy(String legacy, String translated) {
		if (legacy == null || legacy.isBlank() || translated == null || translated.isBlank()) return legacy;
		try {
			Component original = LegacyText.fromLegacy(legacy);
			Component rebuilt = ComponentTranslator.rebuild(original, translated, false, null);
			String out = LegacyText.toLegacy(rebuilt);
			return out == null || out.isBlank() ? legacy : out;
		} catch (Throwable t) {
			return legacy;
		}
	}

	/** Перевод одной строки Tab-листа SBA (legacy §-строка) с сохранением цветов (для тестов/совместимости). */
	public static String translateTabLine(String legacy, boolean playerLine) {
		if (playerLine || legacy == null || legacy.isBlank()) return legacy;
		try {
			SkyTranslateClient c = SkyTranslateClient.instance();
			if (c == null || !c.ready() || !c.active() || c.config() == null || !c.config().enabled) return legacy;
			var cfg = c.config();
			if (cfg.groups == null || !cfg.groups.otherModsMenus) return legacy;
			if (AltState.down()) return legacy;
			Component original = LegacyText.fromLegacy(legacy);
			String plain = original.getString();
			if (plain == null || plain.isBlank()) return legacy;
			TranslationKind kind = TranslationKind.TAB;
			try {
				if (c.service().base() != null && c.service().base().isLocationLine(plain)) kind = TranslationKind.LOCATION;
			} catch (Throwable ignored) { }
			TranslationService.Result r = c.service().translate(kind, plain);
			if (r == null || r.pending() || !r.translated() || r.text() == null || r.text().isBlank()) return legacy;
			if (r.text().equals(plain)) return legacy;
			Component rebuilt = ComponentTranslator.rebuild(original, r.text(), false, null);
			String out = LegacyText.toLegacy(rebuilt);
			return out == null || out.isBlank() ? legacy : out;
		} catch (Throwable t) {
			return legacy;
		}
	}
}
