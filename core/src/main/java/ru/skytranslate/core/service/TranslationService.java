package ru.skytranslate.core.service;

import ru.skytranslate.core.cache.StoredTranslation;
import ru.skytranslate.core.cache.TranslationStore;
import ru.skytranslate.core.config.Config;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.data.ItemEntry;
import ru.skytranslate.core.data.TranslationStatus;
import ru.skytranslate.core.llm.LlmBatchResult;
import ru.skytranslate.core.llm.LlmClient;
import ru.skytranslate.core.llm.LlmItem;
import ru.skytranslate.core.prompt.LlmPrompt;
import ru.skytranslate.core.text.MaskedText;
import ru.skytranslate.core.text.StyleMarkup;
import ru.skytranslate.core.text.TextMasker;
import ru.skytranslate.core.text.TermHint;
import ru.skytranslate.core.text.AbilityNameConsistency;
import ru.skytranslate.core.text.LeftoverEnglish;
import ru.skytranslate.core.text.RussianDeclension;
import ru.skytranslate.core.text.TermValidator;
import ru.skytranslate.core.text.TermPretranslator;
import ru.skytranslate.core.text.TextNormalizer;
import ru.skytranslate.core.wiki.WikiClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Оркестратор перевода: ручная правка -> ручная база -> (REVIEW/KEEP) -> LLM-кэш -> LLM.
 * Никогда не блокирует render thread: LLM-запросы уходят в пул, на промахе возвращается оригинал.
 */
public final class TranslationService {
	private static final Logger LOG = Logger.getLogger("SkyTranslate");
	/** Версия ключа auto-кэша: меняется при смене контракта маскирования/склонений, чтобы старые auto не подмешивались. */
	public static final String CACHE_VERSION = "6";
	public enum Origin { ORIGINAL, BASE, USER, LLM, PENDING }

	public record Query(TranslationKind kind, String text, String itemId, String styled) {
		public Query(TranslationKind kind, String text) { this(kind, text, null, null); }
		public Query(TranslationKind kind, String text, String itemId) { this(kind, text, itemId, null); }
	}

	public record Result(String text, Origin origin, boolean pending, String kind, String sourceText) {
		public boolean translated() { return origin == Origin.BASE || origin == Origin.USER || origin == Origin.LLM; }
	}

	public record Event(TranslationKind kind, String sourceText, String translation, Origin origin) {}

	private final Object baseLock = new Object();
	private volatile BaseData base;
	private final TranslationStore store;
	private final Config config;
	private final LlmClient llm;
	private final ExecutorService executor;
	private final Map<String, Boolean> pendingKeys = new ConcurrentHashMap<>();
	/** Ключи, по которым LLM недавно ошиблась/вернула невалидный ответ: не долбим запросами каждый кадр. */
	private final Map<String, Long> failedUntil = new ConcurrentHashMap<>();
	/** Какие строки уже записаны в сборщик непереведённого в этой сессии (чтобы не писать каждый кадр). */
	private final Set<String> missingRecorded = ConcurrentHashMap.newKeySet();
	private final AtomicInteger queued = new AtomicInteger();
	private volatile Consumer<Event> listener;
	private volatile String lastError = "";
	private volatile boolean budgetExceeded = false;
	private volatile WikiClient wiki;
	private volatile String lastPromptHash = "";

	public TranslationService(BaseData base, TranslationStore store, Config config, LlmClient llm) {
		this.base = base;
		this.store = store;
		this.config = config;
		this.llm = llm;
		// Контракт промпта изменился (грамматика/предлоги/контекст) — старые машинные переводы
		// не используем; ручные правки, база и глоссарий остаются. Чистим только auto-записи.
		try { store.purgeAutoExceptVersion(CACHE_VERSION); store.purgeLegacyDeep(); } catch (Throwable ignored) { }
		this.executor = Executors.newFixedThreadPool(2, r -> {
			Thread t = new Thread(r, "SkyTranslate-LLM");
			t.setDaemon(true);
			return t;
		});
	}

	public void setListener(Consumer<Event> listener) { this.listener = listener; }

	public BaseData base() { return base; }
	public TranslationStore store() { return store; }
	public Config config() { return config; }
	public LlmClient llm() { return llm; }
	public String lastError() { return lastError; }
	public boolean budgetExceeded() { return budgetExceeded; }
	public String lastPromptHash() { return lastPromptHash; }
	public int pendingCount() { return pendingKeys.size(); }
	public int queuedCount() { return queued.get(); }

	public void reloadBase(BaseData newBase) {
		synchronized (baseLock) { this.base = newBase; }
	}

	public void setWiki(WikiClient wiki) { this.wiki = wiki; }

	public boolean llmUsable() {
		if (!config.llmEnabled) return false;
		if (config.safeMode) {
			// Безопасный режим разрешает только локальные провайдеры.
			var preset = config.activePreset();
			String url = preset == null || preset.baseUrl == null ? "" : preset.baseUrl.toLowerCase(Locale.ROOT);
			if (!(url.contains("localhost") || url.contains("127.0.0.1"))) return false;
		}
		if (!llm.isConfigured()) return false;
		long[] u = store.usageToday();
		if (config.provider.dailyRequests > 0 && u[0] >= config.provider.dailyRequests) { budgetExceeded = true; return false; }
		if (config.provider.dailyTokens > 0 && u[1] + u[2] >= config.provider.dailyTokens) { budgetExceeded = true; return false; }
		return true;
	}

	public Result translate(TranslationKind kind, String text, String itemId) {
		List<Result> r = translateBatch(List.of(new Query(kind, text, itemId)), "", null, null);
		return r.get(0);
	}

	public Result translate(TranslationKind kind, String text) { return translate(kind, text, null); }

	/**
	 * Готовый перевод без постановки в очередь LLM: USER → база → кэш. Нужен глубокому переводу,
	 * чтобы подставить уже принятый вариант названия предмета и не расходиться с тултипом.
	 */
	public Result existingTranslation(TranslationKind kind, String text) {
		String source = text == null ? "" : text;
		if (source.isBlank() || !groupEnabled(kind)) return null;
		try {
			Result ready = lookupReady(base, new Query(kind, source), source);
			if (ready != null) return ready;
			MaskedText mask = maskFor(kind, source);
			String llmKey = kind.id + "|v" + CACHE_VERSION + "|" + TextNormalizer.normalizeKey(mask.masked);
			for (String ck : cacheKeysFor(kind, llmKey, mask)) {
				StoredTranslation st = store.get(ck);
				if (st == null || st.isUser()) continue;
				String restored = mask.restore(st.translation());
				if (restored != null && !(isNameKind(kind) && TextNormalizer.clean(restored).equalsIgnoreCase(TextNormalizer.clean(source)))) {
					return new Result(restored, Origin.LLM, false, kind.id, source);
				}
			}
		} catch (Throwable ignored) { }
		return null;
	}

	/**
	 * Батч: сначала ищем готовое (USER -> база -> LLM-кэш), остальное одним запросом отправляем в LLM.
	 * @param context контекст для LLM (например, «тултип предмета Hyperion»); пустая строка допустима.
	 * @param surface поверхность для сборщика непереведённого.
	 */
	public List<Result> translateBatch(List<Query> queries, String context, String surface, Consumer<List<Result>> onReady) {
		List<Result> out = new ArrayList<>(queries.size());
		if (queries.isEmpty()) return out;
		if (!config.enabled) {
			for (Query q : queries) out.add(new Result(q.text(), Origin.ORIGINAL, false, q.kind().id, q.text()));
			return out;
		}
		BaseData b = base;
		// Промежуточные данные для LLM-батча: индекс в out -> (mask, llmKey, query)
		List<Integer> unresolvedIdx = new ArrayList<>();
		List<MaskedText> masks = new ArrayList<>();
		List<MaskedText> requestMasks = new ArrayList<>();
		List<String> llmKeys = new ArrayList<>();
		List<Query> unresolvedQueries = new ArrayList<>();
		for (Query q : queries) {
			String source = q.text() == null ? "" : q.text();
			String styledSource = q.styled() == null ? source : q.styled();
			if (source.isBlank()) {
				out.add(new Result(source, Origin.ORIGINAL, false, q.kind().id, source));
				continue;
			}
			// Группа проверяется ПЕРВОЙ: выключенная группа отключает и ручные переводы,
			// и базу, и кэш нейросети — всё остаётся оригиналом.
			if (!groupEnabled(q.kind())) {
				out.add(new Result(source, Origin.ORIGINAL, false, q.kind().id, source));
				continue;
			}
			// Готовое: ручная правка USER -> ручная база/глоссарий (без нейросети).
			Result r = lookupReady(b, q, source);
			if (r != null) {
				out.add(r);
				continue;
			}
			// Чистые числа/символы, Roman numerals и уже русский текст переводить не нужно — не тратим запрос.
			if (!needsTranslation(source, q.kind())) {
				out.add(new Result(source, Origin.ORIGINAL, false, q.kind().id, source));
				continue;
			}
			MaskedText mask = maskFor(q.kind(), styledSource);
			String llmKey = q.kind().id + "|v" + CACHE_VERSION + "|" + TextNormalizer.normalizeKey(mask.masked);
			// Уже сохранённые переводы из кэша показываются и при выключенном нейросетевом переводе:
			// выключатель запрещает новые обращения к нейросети, но не прячет готовые переводы.
			// (Ручные правки/база/глоссарий проверены выше; выключенная группа отсекает всё раньше.)
			StoredTranslation cached = null;
			for (String ck : cacheKeysFor(q.kind(), llmKey, mask)) {
				StoredTranslation st = store.get(ck);
				if (st != null && !st.isUser()) { cached = st; break; }
			}
			if (cached != null) {
				String restored = mask.restore(cached.translation());
				if (restored != null) {
					// Старый кэш мог сохранить «перевод», совпадающий с оригиналом (модель вернула
					// английское название предмета). Для имён такой кэш не используем — пробуем заново.
					boolean sameName = isNameKind(q.kind()) && TextNormalizer.clean(restored).equalsIgnoreCase(TextNormalizer.clean(source));
					// Старый кэш мог сохранить полупереведённую строку (смесь английского и русского):
					// не показываем её как готовую, а при включённой нейросети запрашиваем заново.
					boolean leftover = !sameName && LeftoverEnglish.isBlocking(source, restored, q.kind(), b);
					boolean markupOk = StyleMarkup.validate(mask.masked, restored)
							|| (StyleMarkup.hasMarkup(mask.masked) && !StyleMarkup.hasMarkup(restored));
					if (!sameName && !leftover && markupOk) {
						out.add(new Result(restored, Origin.LLM, false, q.kind().id, source));
						continue;
					}
				}
			}
			// Нейросетевой перевод выключен: новых запросов нет, незнакомые строки остаются оригиналом.
			if (!config.llmEnabled) {
				out.add(new Result(source, Origin.ORIGINAL, false, q.kind().id, source));
				recordMissingOnce(q.kind(), source, surface, llmKey);
				continue;
			}
			long until = failedUntil.getOrDefault(llmKey, 0L);
			if (until > System.currentTimeMillis()) {
				// Недавняя ошибка/невалидный ответ: не повторяем запрос на каждом кадре.
				out.add(new Result(source, Origin.ORIGINAL, false, q.kind().id, source));
				recordMissingOnce(q.kind(), source, surface, llmKey);
				continue;
			}
			// Нет готового перевода: оригинал + задача в нейросеть (если разрешено)
			out.add(new Result(source, Origin.PENDING, true, q.kind().id, source));
			int idx = out.size() - 1;
			unresolvedIdx.add(idx);
			masks.add(mask);
			// Предперевод: известные ручные термины подставляем по-русски ДО отправки в нейросеть;
			// модель не переводит их повторно. Плейсхолдеры чисел/KEEP должны совпасть с оригиналом,
			// иначе предперевод для этой строки отключается (кэш и восстановление остаются корректными).
			MaskedText reqMask = mask;
			try {
				String pre = TermPretranslator.apply(b, styledSource);
				if (pre != null && !pre.equals(styledSource)) {
					MaskedText pm = maskFor(q.kind(), pre);
					if (pm.values().equals(mask.values())) reqMask = pm;
				}
			} catch (Throwable ignored) { }
			requestMasks.add(reqMask);
			llmKeys.add(llmKey);
			unresolvedQueries.add(q);
		}
		if (!unresolvedQueries.isEmpty()) {
			boolean canLlm = llmUsable();
			if (!canLlm) {
				// Оригинал и сборщик непереведённого
				for (int j = 0; j < unresolvedQueries.size(); j++) {
					Query q = unresolvedQueries.get(j);
					int idx = unresolvedIdx.get(j);
					out.set(idx, new Result(q.text(), Origin.ORIGINAL, false, q.kind().id, q.text()));
					recordMissingOnce(q.kind(), q.text(), surface, llmKeys.get(j));
				}
			} else {
				// Собираем батчи, соблюдая лимиты; дубликаты llmKey отправляем один раз.
				Map<String, LlmItem> unique = new LinkedHashMap<>();
				Map<String, MaskedText> maskByKey = new LinkedHashMap<>();
				Map<String, Query> queryByKey = new LinkedHashMap<>();
				for (int j = 0; j < unresolvedQueries.size(); j++) {
					String key = llmKeys.get(j);
					Query q = unresolvedQueries.get(j);
					recordMissingOnce(q.kind(), q.text(), surface, key);
					if (pendingKeys.containsKey(key)) continue;
					if (!unique.containsKey(key)) {
						String id = Integer.toString(unique.size());
						unique.put(key, new LlmItem(id, q.kind(), requestMasks.get(j).masked));
						maskByKey.put(key, masks.get(j));
						queryByKey.put(key, q);
					}
				}
				if (!unique.isEmpty()) submitBatches(unique, maskByKey, queryByKey, out, unresolvedIdx, llmKeys, context, onReady);
				else {
					// всё уже в полёте: уведомим onReady не нужно — чат обновится по событию
				}
			}
		}
		return out;
	}

	/**
	 * Ключи кэша для чтения: основной и совместимые со старыми версиями.
	 * Раньше имена NPC/голограмм и все строки тултипа (включая способности) кэшировались
	 * под mob_name/lore_line; после разделения видов переводы из старого кэша должны
	 * оставаться доступными (в том числе при выключенной нейросети).
	 */
	private static java.util.List<String> cacheKeysFor(TranslationKind kind, String llmKey, MaskedText mask) {
		java.util.List<String> keys = new java.util.ArrayList<>(3);
		keys.add(llmKey);
		String suffix = "|v" + CACHE_VERSION + "|" + TextNormalizer.normalizeKey(mask.masked);
		switch (kind) {
			case NPC_NAME -> keys.add("mob_name" + suffix);
			case MOB_NAME -> keys.add("npc_name" + suffix);
			case ABILITY, STAT -> keys.add("lore_line" + suffix);
			case LORE_LINE -> { keys.add("ability" + suffix); keys.add("stat" + suffix); }
			default -> { }
		}
		return keys;
	}

	/** Имена, для которых английский «перевод», совпавший с оригиналом, считается неудачей. */
	static boolean isNameKind(TranslationKind kind) {
		return kind == TranslationKind.ITEM_NAME || kind == TranslationKind.MOB_NAME || kind == TranslationKind.NPC_NAME;
	}

	/** Готовые ручные переводы: USER -> база -> KEEP/REVIEW. Нейросеть/кэш здесь не участвуют. */
	private Result lookupReady(BaseData b, Query q, String source) {
		// Выключенная группа отключает даже ручные правки и базу.
		if (!groupEnabled(q.kind())) return new Result(source, Origin.ORIGINAL, false, q.kind().id, source);
		String literalKey = q.kind().id + "|" + TextNormalizer.normalizeKey(source);
		StoredTranslation user = store.getUser(literalKey);
		if (user != null) return new Result(user.translation(), Origin.USER, false, q.kind().id, source);

		// Точное совпадение строки с ручным термином: не зависим от LLM и склонения.
		String exactTerm = b.lookupTermExact(source);
		if (exactTerm != null && !exactTerm.isBlank()) return new Result(exactTerm, Origin.BASE, false, q.kind().id, source);
		if (b.isKeepTerm(source)) return new Result(source, Origin.ORIGINAL, false, q.kind().id, source);

		// База
		String baseRu = null;
		boolean baseKeep = false, baseReview = false;
		if (q.kind() == TranslationKind.ITEM_NAME) {
			ItemEntry e = b.findItemByName(source);
			if (e == null && q.itemId() != null) e = b.findById(q.itemId());
			if (e != null) {
				if (e.isNameManual()) baseRu = e.ruName;
				else if (e.isNameKeep()) baseKeep = true;
				else if (e.isNameReview()) baseReview = true;
			}
		} else if (q.kind() == TranslationKind.ITEM_LORE || q.kind() == TranslationKind.LORE_LINE) {
			baseRu = b.lookupLoreLine(source);
		} else if (q.kind() == TranslationKind.ABILITY) {
			// Только точное название способности: заголовок «Ability: …» переводится целиком
			// нейросетью/кэшем, чтобы не потерять префикс и остальной текст строки.
			baseRu = b.lookupAbilityExact(source);
		} else if (q.kind() == TranslationKind.STAT) {
			baseRu = b.lookupStat(source);
		} else if (q.kind() == TranslationKind.NPC_NAME) {
			ItemEntry e = b.findEntity("npc", source);
			if (e != null && e.isNameManual()) baseRu = e.ruName;
			else if (e != null) { baseKeep = e.isNameKeep(); baseReview = e.isNameReview(); }
		} else if (q.kind() == TranslationKind.MOB_NAME) {
			ItemEntry e = b.findEntity("mob", source);
			if (e != null && e.isNameManual()) baseRu = e.ruName;
			else if (e != null) { baseKeep = e.isNameKeep(); baseReview = e.isNameReview(); }
		} else if (q.kind() == TranslationKind.LOCATION) {
			ItemEntry e = b.findEntity("location", source);
			if (e != null && e.isNameManual()) baseRu = e.ruName;
			else if (e != null) { baseKeep = e.isNameKeep(); baseReview = e.isNameReview(); }
		} else if (q.kind() == TranslationKind.ENCHANTMENT || q.kind() == TranslationKind.REFORGE
				|| q.kind() == TranslationKind.RARITY || q.kind() == TranslationKind.UI
				|| q.kind() == TranslationKind.MENU_TITLE || q.kind() == TranslationKind.SIDEBAR
				|| q.kind() == TranslationKind.TAB || q.kind() == TranslationKind.ACTION_BAR
				|| q.kind() == TranslationKind.TITLE || q.kind() == TranslationKind.BOSS_BAR
				|| q.kind() == TranslationKind.SIGN) {
			baseRu = b.lookupUi(source);
		}
		if (baseRu != null && !baseRu.isBlank()) {
			return new Result(baseRu, Origin.BASE, false, q.kind().id, source);
		}
		if (baseReview && config.showReview) {
			// REVIEW-переводы базы: показываем только при включённой настройке; для этого нужен сам текст.
			// lookupReady не хранит его в baseRu; обработаем в lookupReviewBase ниже.
			String review = reviewBase(b, q, source);
			if (review != null) return new Result(review, Origin.BASE, false, q.kind().id, source);
		}
		// Ванильные названия из языковых файлов игры (предметы/мобы/эффекты в UI): всегда,
		// если в ручной базе нет записи/KEEP/REVIEW. Отдельного переключателя больше нет.
		if (baseRu == null && !baseKeep && !baseReview
				&& (q.kind() == TranslationKind.ITEM_NAME || q.kind() == TranslationKind.MOB_NAME
				|| q.kind() == TranslationKind.UI)) {
			String vanilla = b.lookupVanilla(source);
			if (vanilla != null && !vanilla.isBlank()) {
				return new Result(vanilla, Origin.BASE, false, q.kind().id, source);
			}
		}
		if (baseKeep) {
			return new Result(source, Origin.ORIGINAL, false, q.kind().id, source);
		}
		return null; // нужен LLM
	}

	private String reviewBase(BaseData b, Query q, String source) {
		if (q.kind() == TranslationKind.ITEM_NAME) {
			ItemEntry e = b.findItemByName(source);
			if (e == null && q.itemId() != null) e = b.findById(q.itemId());
			if (e != null && e.isNameReview()) return e.ruName;
		} else if (q.kind() == TranslationKind.NPC_NAME) {
			ItemEntry e = b.findEntity("npc", source); if (e != null && e.isNameReview()) return e.ruName;
		} else if (q.kind() == TranslationKind.MOB_NAME) {
			ItemEntry e = b.findEntity("mob", source); if (e != null && e.isNameReview()) return e.ruName;
		} else if (q.kind() == TranslationKind.LOCATION) {
			ItemEntry e = b.findEntity("location", source); if (e != null && e.isNameReview()) return e.ruName;
		}
		return null;
	}

	private void submitBatches(Map<String, LlmItem> unique, Map<String, MaskedText> maskByKey,
			Map<String, Query> queryByKey, List<Result> out, List<Integer> unresolvedIdx, List<String> llmKeys,
			String context, Consumer<List<Result>> onReady) {
		// Индекс ключа -> позиция в out (для обновления, если LLM успеет до возврата — не блокируем, просто вернём PENDING)
		// Разбиваем по лимитам; один батч — один HTTP-запрос.
		List<List<Map.Entry<String, LlmItem>>> chunks = new ArrayList<>();
		List<Map.Entry<String, LlmItem>> cur = new ArrayList<>();
		int chars = 0, items = 0;
		for (Map.Entry<String, LlmItem> e : unique.entrySet()) {
			int len = e.getValue().maskedText().length();
			if (!cur.isEmpty() && (items >= Math.max(1, config.limits.maxBatchItems) || chars + len > Math.max(200, config.limits.maxBatchChars))) {
				chunks.add(cur); cur = new ArrayList<>(); chars = 0; items = 0;
			}
			cur.add(e); chars += len; items++;
		}
		if (!cur.isEmpty()) chunks.add(cur);
		for (List<Map.Entry<String, LlmItem>> chunk : chunks) {
			List<LlmItem> itemsForReq = new ArrayList<>();
			for (var e : chunk) itemsForReq.add(e.getValue());
			for (var e : chunk) pendingKeys.put(e.getKey(), Boolean.TRUE);
			queued.incrementAndGet();
			executor.submit(() -> runBatch(chunk, maskByKey, queryByKey, context, onReady));
		}
	}

	private void runBatch(List<Map.Entry<String, LlmItem>> chunk, Map<String, MaskedText> maskByKey,
			Map<String, Query> queryByKey, String context, Consumer<List<Result>> onReady) {
		try {
			BaseData b = base;
			// Термины, которые встретились в исходниках батча: LLM обязана их использовать (в любой словоформе).
			Map<String, List<TermHint>> requiredByKey = new LinkedHashMap<>();
			List<TermHint> batchHints = new ArrayList<>();
			Set<String> hintSeen = new LinkedHashSet<>();
			for (var e : chunk) {
				Query q = queryByKey.get(e.getKey());
				List<TermHint> req = q == null ? List.of() : b.findTermHints(q.text());
				requiredByKey.put(e.getKey(), req);
				for (TermHint h : req) {
					if (hintSeen.add(h.en().toLowerCase(Locale.ROOT))) batchHints.add(h);
				}
			}
			String promptTier = promptTierFor(chunk, queryByKey);
			String sysBase;
			if (promptTier.equals("compact")) sysBase = LlmPrompt.systemPromptCompact(batchHints);
			else if (promptTier.equals("chat")) sysBase = LlmPrompt.systemPromptChat(batchHints);
			else sysBase = LlmPrompt.systemPrompt(b, batchHints);
			String hash = LlmPrompt.hash(b, llm.model() + (promptTier.equals("full") ? "" : "|" + promptTier));
			lastPromptHash = hash;
			List<LlmItem> itemsForReq = new ArrayList<>();
			for (var e : chunk) itemsForReq.add(e.getValue());
			// RAG: для описаний/диалогов (AUTO/ALWAYS) подтягиваем контекст вики по названию предмета/NPC.
			String llmContext = context == null ? "" : context;
			WikiClient wc = wiki;
			if (wc != null && wc.enabled() && ragKind(queryByKey, chunk)) {
				String mode = config.wiki == null || config.wiki.mode == null ? "AUTO" : config.wiki.mode.trim().toUpperCase(Locale.ROOT);
				if (mode.equals("AUTO") || mode.equals("ALWAYS")) {
					String wq = wikiQuery(context, queryByKey, chunk);
					if (wq != null && !wq.isBlank()) {
						try {
							WikiClient.WikiResult wr = wc.contextFor(wq);
							if (wr != null && wr.hasContext()) {
								llmContext = llmContext + "\n\n" + wr.context();
								LOG.log(Level.INFO, "Wiki RAG: {0} chars for «{1}»", new Object[]{wr.context().length(), wq});
							}
						} catch (Throwable t) {
							LOG.log(Level.FINE, "Wiki RAG skipped: {0}", t.toString());
						}
					}
				}
			}
			String extra = "";
			for (int attempt = 0; attempt < 2; attempt++) {
				long t0 = System.currentTimeMillis();
				Set<String> sameNameKeys = new LinkedHashSet<>();
				LlmBatchResult res = llm.translate(itemsForReq, llmContext, sysBase + extra);
				store.addUsage(1, res.promptTokens, res.completionTokens);
				StringBuilder reqKinds = new StringBuilder();
				for (var e : chunk) {
					Query q = queryByKey.get(e.getKey());
					if (reqKinds.length() > 0) reqKinds.append(',');
					reqKinds.append(q == null || q.kind() == null ? "?" : q.kind().id);
				}
				// Метрики без текстов: сколько запросов/токенов/символов промпта и контекста ушло.
				store.logLlmRequest(reqKinds.toString(), chunk.size(), res.promptTokens, res.completionTokens,
						(sysBase + extra).length(), llmContext.length(), System.currentTimeMillis() - t0);
				if (config.debug) {
					LOG.log(Level.INFO, "LLM metrics: items={0} kinds=[{1}] sysChars={2} ctxChars={3} promptTokens={4} completionTokens={5} ms={6}",
							new Object[]{chunk.size(), reqKinds, (sysBase + extra).length(), llmContext.length(), res.promptTokens, res.completionTokens, System.currentTimeMillis() - t0});
				}
				if (!res.ok) {
					lastError = res.error;
					LOG.log(Level.WARNING, "LLM batch failed: {0} (HTTP {1})", new Object[]{res.error, res.httpStatus});
					long until = System.currentTimeMillis() + (res.httpStatus == 429 ? 60_000L : 120_000L);
					for (var e : chunk) { pendingKeys.remove(e.getKey()); failedUntil.put(e.getKey(), until); }
					return;
				}
				lastError = "";
				Map<String, String> restoredByKey = new LinkedHashMap<>();
				Map<String, String> maskedByKey = new LinkedHashMap<>();
				Map<String, String> invalidByKey = new LinkedHashMap<>();
				Set<String> markupInvalid = new LinkedHashSet<>();
				Map<String, List<String>> leftoverByKey = new LinkedHashMap<>();
				Set<String> blockingLeftover = new LinkedHashSet<>();
				List<String> abilityConflicts = new ArrayList<>();
				List<AbilityNameConsistency.NamedAbility> abilityNames = AbilityNameConsistency.parse(context);
				List<String> violated = new ArrayList<>();
				List<TermHint> violatedHints = new ArrayList<>();
				Set<String> violatedSeen = new LinkedHashSet<>();
				for (var e : chunk) {
					String key = e.getKey();
					LlmItem item = e.getValue();
					String translated = res.translations.get(item.id());
					if (translated != null) translated = TextNormalizer.stripStress(translated);
					MaskedText mask = maskByKey.get(key);
					String restored = (translated == null || translated.isBlank() || mask == null) ? null : mask.restore(translated);
					if (restored != null && mask != null && !StyleMarkup.validate(mask.masked, restored)) {
						String repaired = StyleMarkup.repairIcons(mask.masked, translated == null ? null : translated.trim());
						if (repaired != null) {
							String rr = mask.restore(repaired);
							if (rr != null && StyleMarkup.validate(mask.masked, rr)) {
								translated = repaired;
								restored = rr;
							}
						}
					}
					if (restored != null && mask != null && !StyleMarkup.validate(mask.masked, restored)) {
						markupInvalid.add(key);
						invalidByKey.put(key, "потеряна/сломана стилевая разметка или иконки");
						restored = null;
					}
					if (restored != null && isNameKind(item.kind())) {
						Query srcQ = queryByKey.get(key);
						String srcText = srcQ == null ? item.maskedText() : srcQ.text();
						if (TextNormalizer.clean(restored).equalsIgnoreCase(TextNormalizer.clean(srcText))) {
							sameNameKeys.add(key);
							restored = null;
						}
					}
					if (restored == null || restored.isBlank()) {
						if (!invalidByKey.containsKey(key)) {
							invalidByKey.put(key, translated == null ? "модель не вернула строку" : (sameNameKeys.contains(key) ? "название осталось на английском" : "потеряны/дублированы плейсхолдеры"));
						}
						continue;
					}
					String maskedTranslation = translated.trim();
					if (RussianDeclension.applies(item.kind())) {
						// Детерминированное склонение характеристик: даже если модель скопировала именительный
						// падеж из предперевода/термина («Даёт +45 Обучаемость бою», «Ускорение Скорость добычи»),
						// исправляем по английскому контексту до валидации, кэша и показа.
						Query caseQ = queryByKey.get(key);
						String caseSource = caseQ == null ? item.maskedText() : caseQ.text();
						try {
							String fixed = RussianDeclension.fixStatCases(b, caseSource, maskedTranslation);
							if (fixed != null && !fixed.equals(maskedTranslation)) {
								String fixedRestored = mask.restore(fixed);
								if (fixedRestored != null && !fixedRestored.isBlank()
										&& StyleMarkup.validate(mask.masked, fixedRestored)) {
									maskedTranslation = fixed;
									restored = fixedRestored;
								}
							}
						} catch (Throwable ignored) { }
					}
					restoredByKey.put(key, restored);
					maskedByKey.put(key, maskedTranslation);
					Query srcQ2 = queryByKey.get(key);
					String srcForLeft = srcQ2 == null ? item.maskedText() : srcQ2.text();
					List<String> left = LeftoverEnglish.find(srcForLeft, restored, item.kind(), b);
					if (!left.isEmpty()) {
						leftoverByKey.put(key, left);
						if (LeftoverEnglish.isBlocking(srcForLeft, restored, item.kind(), b)) blockingLeftover.add(key);
					}
					if (!abilityNames.isEmpty() && RussianDeclension.applies(item.kind())) {
						String ac = AbilityNameConsistency.conflict(abilityNames, srcForLeft, restored);
						if (ac != null && !abilityConflicts.contains(ac)) abilityConflicts.add(ac);
					}
					for (TermHint miss : TermValidator.missing(restored, requiredByKey.getOrDefault(key, List.of()))) {
						String v = miss.en() + " => " + miss.ru();
						if (violatedSeen.add(v)) { violated.add(v); violatedHints.add(miss); }
					}
				}
				boolean retrySame = !sameNameKeys.isEmpty();
				boolean retryTerms = !violated.isEmpty() && retryWorthy(violatedHints);
				boolean retryLeft = !leftoverByKey.isEmpty();
				boolean retryAbility = !abilityConflicts.isEmpty();
				boolean retryMarkup = !markupInvalid.isEmpty();
				if (attempt == 0 && (retrySame || retryLeft || retryAbility || retryMarkup || (retryTerms && invalidByKey.size() < chunk.size()))) {
					List<String> reasons = new ArrayList<>();
					if (retryMarkup) {
						LOG.log(Level.INFO, "LLM broke style markup/icons for {0} item(s); retrying once", markupInvalid.size());
						reasons.add("сломана стилевая разметка ⟦sN⟧…⟦/sN⟧: сохрани каждую пару маркеров ровно один раз без вложенности и переноса через границы, перенеси маркеры вместе с их русскими фрагментами, а иконки оставь внутри тех же маркеров без потерь и дублей");
					}
					if (retrySame) {
						LOG.log(Level.INFO, "LLM left {0} name(s) in English; retrying once", sameNameKeys.size());
						reasons.add("названия предметов/мобов/NPC остались на английском — переведи или транслитерируй их по-русски (имена собственные — кириллицей), не оставляй английский текст, кроме KEEP-терминов и аббревиатур вроде SkyBlock");
					}
					if (retryTerms) {
						LOG.log(Level.INFO, "LLM didn''t use required terms {0}; retrying once with stricter prompt", violated);
						reasons.add("не использованы обязательные термины: " + String.join("; ", violated) + " — используй их в правильной форме (склонение/число допустимо), не заменяй синонимами");
					}
					if (retryAbility) {
						LOG.log(Level.INFO, "LLM ignored ability name {0}; retrying once", abilityConflicts);
						reasons.add("описание способности должно использовать термин из её названия — " + String.join("; ", abilityConflicts));
					}
					if (retryLeft) {
						List<String> words = new ArrayList<>();
						for (List<String> ws : leftoverByKey.values()) for (String w : ws) if (!words.contains(w)) words.add(w);
						LOG.log(Level.INFO, "LLM left English words in translation {0}; retrying once", words);
						reasons.add("в переводе остались английские слова: " + String.join(", ", words)
								+ " — переведи или транслитерируй их по-русски (кроме KEEP-терминов и аббревиатур)");
					}
					extra = "\nВАЖНО: в предыдущем ответе " + String.join("; ", reasons) + ". Верни JSON заново для всех id.";
					continue;
				}
				// Если после повтора разметка всё ещё сломана — показываем перевод без разметки
				// (старый запасной способ раскраски), чтобы строка не осталась английской.
				if (attempt == 1 && !markupInvalid.isEmpty()) {
					for (var e : chunk) {
						String key = e.getKey();
						if (!markupInvalid.contains(key) || restoredByKey.containsKey(key)) continue;
						LlmItem item = e.getValue();
						MaskedText mask = maskByKey.get(key);
						String raw = res.translations.get(item.id());
						if (raw == null || raw.isBlank() || mask == null) continue;
						raw = TextNormalizer.stripStress(raw).trim();
						String plainMarked = StyleMarkup.strip(raw);
						String plainRestored = mask.restore(plainMarked);
						if (plainRestored != null && !plainRestored.isBlank()) {
							restoredByKey.put(key, plainRestored);
							maskedByKey.put(key, plainMarked);
							invalidByKey.remove(key);
							markupInvalid.remove(key);
						}
					}
				}
				// После второго ответа полупереведённые строки не сохраняем: лучше оставить оригинал,
				// чем показывать смесь «Take ... less damage ... эндер-мобов».
				if (!leftoverByKey.isEmpty()) {
					for (var le : leftoverByKey.entrySet()) {
						if (!blockingLeftover.contains(le.getKey())) {
							LOG.log(Level.INFO, "LLM kept single proper name {0}; accepting translation", le.getValue());
							continue;
						}
						invalidByKey.put(le.getKey(), "остались английские слова: " + String.join(", ", le.getValue()));
						restoredByKey.remove(le.getKey());
					}
					if (!blockingLeftover.isEmpty()) LOG.log(Level.WARNING, "LLM leftover English after retry: {0}", blockingLeftover);
				}
				if (!abilityConflicts.isEmpty()) LOG.log(Level.WARNING, "LLM ability-name conflict after retry: {0}", abilityConflicts);
				if (!violated.isEmpty()) LOG.log(Level.WARNING, "LLM term validation failed after retry: {0}", violated);
				if (!invalidByKey.isEmpty()) LOG.log(Level.WARNING, "LLM returned no/invalid translation: {0}", invalidByKey);
				List<Event> events = new ArrayList<>();
				for (var e : chunk) {
					String key = e.getKey();
					LlmItem item = e.getValue();
					Query q = queryByKey.get(key);
					String sourceText = q == null ? item.maskedText() : q.text();
					String restored = restoredByKey.get(key);
					if (restored == null) {
						failedUntil.put(key, System.currentTimeMillis() + 300_000L);
						pendingKeys.remove(key);
						continue;
					}
					MaskedText mask = maskByKey.get(key);
					// Храним версию с плейсхолдерами: она переиспользуется для других чисел.
					String maskedTranslation = maskedByKey.get(key);
					store.putLlm(key, item.kind().id, sourceText, TextNormalizer.normalizeKey(mask.masked), maskedTranslation,
							context, llm.model(), hash);
					store.removeMissing(item.kind().id, TextNormalizer.normalizeKey(sourceText));
					pendingKeys.remove(key);
					events.add(new Event(item.kind(), sourceText, restored, Origin.LLM));
				}
				if (!events.isEmpty()) {
					Consumer<Event> l = listener;
					if (l != null) for (Event ev : events) { try { l.accept(ev); } catch (Exception ignored) { } }
				}
				return;
			}
		} catch (Exception ex) {
			lastError = "Ошибка перевода: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
			LOG.log(Level.WARNING, "LLM batch exception", ex);
			for (var e : chunk) { pendingKeys.remove(e.getKey()); failedUntil.put(e.getKey(), System.currentTimeMillis() + 120_000L); }
		} finally {
			for (var e : chunk) pendingKeys.remove(e.getKey());
			queued.decrementAndGet();
		}
	}

	/** RAG нужен для описаний/диалогов, но не для имён, статов и UI. */
	private static boolean ragKind(Map<String, Query> queryByKey, List<Map.Entry<String, LlmItem>> chunk) {
		for (var e : chunk) {
			Query q = queryByKey.get(e.getKey());
			if (q == null || q.kind() == null) continue;
			switch (q.kind()) {
				case LORE_LINE, ITEM_LORE, CHAT_NPC, QUEST -> { return true; }
				default -> { }
			}
		}
		return false;
	}

	/** Извлечь из context название предмета или NPC для поиска по вики. */
	private static String wikiQuery(String context, Map<String, Query> queryByKey, List<Map.Entry<String, LlmItem>> chunk) {
		if (context != null && !context.isBlank()) {
			String first = context;
			int nl = first.indexOf('\n');
			if (nl >= 0) first = first.substring(0, nl);
			String tip = "Hypixel SkyBlock item tooltip: ";
			if (first.startsWith(tip)) {
				String q = first.substring(tip.length()).trim();
				if (!q.isEmpty()) return q;
			}
			int npc = context.indexOf("NPC ");
			if (npc >= 0) {
				int end = context.indexOf(':', npc);
				if (end > npc + 4) {
					String q = context.substring(npc + 4, end).trim();
					if (!q.isEmpty()) return q;
				}
			}
		}
		return null;
	}

	/**
	 * Стоит ли переспрашивать модель из-за неиспользованных терминов. Повтор — это полный второй запрос,
	 * поэтому он оправдан только для «строгих» терминов (многословные или длинные имена/бренды).
	 * Короткие/common-слова вроде "Stats" или "End" модель естественно переводит синонимом;
	 * принудительный ретрай стоил ~17% токенов сессии и портил текст («Ends in» → «Край»).
	 */
	static boolean retryWorthy(List<TermHint> violated) {
		if (violated == null) return false;
		for (TermHint h : violated) {
			if (h == null || h.en() == null) continue;
			String en = h.en().trim();
			if (en.contains(" ") || en.length() >= 7) return true;
		}
		return false;
	}

	/** Короткие одиночные подписи: можно использовать компактный системный промпт. */
	static boolean compactKind(TranslationKind kind) {
		if (kind == null) return false;
		return switch (kind) {
			case ITEM_NAME, MOB_NAME, NPC_NAME, MENU_TITLE, RARITY, ENCHANTMENT, REFORGE, LOCATION, SIGN -> true;
			default -> false;
		};
	}

	/** Батч целиком состоит из коротких подписей — значит, компактный промпт применим ко всем строкам. */
	static boolean compactBatch(List<Map.Entry<String, LlmItem>> chunk, Map<String, Query> queryByKey) {
		if (chunk == null || chunk.isEmpty()) return false;
		for (var e : chunk) {
			Query q = queryByKey.get(e.getKey());
			if (q == null || !compactKind(q.kind())) return false;
		}
		return true;
	}

	/** Чат (системные/игроки) без NPC/квестов — можно средний промпт без правил про предметы и вики. */
	static boolean chatBatch(List<Map.Entry<String, LlmItem>> chunk, Map<String, Query> queryByKey) {
		if (chunk == null || chunk.isEmpty()) return false;
		for (var e : chunk) {
			Query q = queryByKey.get(e.getKey());
			if (q == null || q.kind() == null) return false;
			if (q.kind() != TranslationKind.CHAT_SYSTEM && q.kind() != TranslationKind.PLAYER_CHAT) return false;
		}
		return true;
	}

	/** Какой системный промпт использовать для батча: compact (подписи), chat (системный чат/игроки) или full. */
	static String promptTierFor(List<Map.Entry<String, LlmItem>> chunk, Map<String, Query> queryByKey) {
		if (compactBatch(chunk, queryByKey)) return "compact";
		if (chatBatch(chunk, queryByKey)) return "chat";
		return "full";
	}

	/** Малые числа оставляем цифрами только в связном тексте, где важно согласование числа. */
	private static boolean allowSmallNumbers(TranslationKind kind) {
		if (kind == null) return true;
		return switch (kind) {
			case LORE_LINE, ITEM_LORE, CHAT_NPC, CHAT_SYSTEM, QUEST, PLAYER_CHAT, ABILITY, STAT, UI, ENCHANTMENT, REFORGE -> true;
			// Динамические/короткие поверхности: таймеры, счётчики, страницы, уровни, редкости.
			default -> false;
		};
	}

	private MaskedText maskFor(TranslationKind kind, String source) {
		return TextMasker.mask(source, base, allowSmallNumbers(kind));
	}

	/** Нужен ли вообще LLM: есть латинские буквы (не только Roman numerals) и это не чистая кириллица/символы. */
	static boolean needsTranslation(String source, TranslationKind kind) {
		if (source == null || source.isBlank()) return false;
		String clean = TextNormalizer.clean(source);
		boolean latin = false;
		boolean otherLetter = false;
		for (int i = 0; i < clean.length(); ) {
			int cp = clean.codePointAt(i);
			i += Character.charCount(cp);
			if ((cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z')) { latin = true; continue; }
			if (Character.isLetter(cp)) otherLetter = true;
		}
		if (!latin) return false; // только цифры/символы/кириллица
		if (otherLetter) return true; // смешанный текст с кириллицей — пусть решает LLM
		// Только латиница: если это исключительно римские цифры (I, IV, XII...), переводить нечего.
		String core = clean.replaceAll("[^A-Za-z]", "").toUpperCase(Locale.ROOT);
		if (core.isEmpty()) return false;
		if (core.matches("[IVXLC]+") && clean.replaceAll("[IVXLCivxlc\\s]", "").isEmpty()) return false;
		return true;
	}

	private void recordMissingOnce(TranslationKind kind, String source, String surface, String dedupeKey) {
		if (!config.collectMissing || source == null || source.isBlank()) return;
		if (dedupeKey != null && !missingRecorded.add(dedupeKey)) return;
		String norm = TextNormalizer.normalizeKey(source);
		if (norm.isEmpty()) return;
		store.recordMissing(kind.id, source, norm, surface);
	}

	private static String abbreviate(String s) {
		if (s == null) return "";
		return s.length() <= 80 ? s : s.substring(0, 80) + "…";
	}

	public boolean groupEnabled(TranslationKind kind) {
		Config.Groups g = config.groups;
		if (g == null) return true;
		return switch (kind) {
			// Предметы
			case ITEM_NAME -> g.itemNames;
			case STAT -> g.itemStats;
			case ITEM_LORE, LORE_LINE -> g.itemLore;
			case ABILITY -> g.abilities;
			// Чат
			case CHAT_NPC, QUEST -> g.npcDialogue;
			case PLAYER_CHAT -> g.playerMessages;
			case CHAT_SYSTEM -> g.systemMessages;
			// Сущности
			case MOB_NAME -> g.mobs;
			case NPC_NAME -> g.npcs;
			// Другое
			case MENU_TITLE -> g.containerTitles;
			case BOSS_BAR -> g.bossBar;
			case SIGN -> g.signs;
			case LOCATION -> g.locations;
			// Внутренние/всегда включённые виды: scoreboard, tab, action bar, крупные надписи,
			// зачарования/редкости/перековки и ванильные UI-названия (эффекты и т.п.).
			case UI, SIDEBAR, TAB, ACTION_BAR, TITLE, ENCHANTMENT, REFORGE, RARITY -> true;
		};
	}

	/** Ручная правка из UI: сохраняется как USER и перекрывает базу/auto. */
	public boolean saveUser(TranslationKind kind, String source, String translation) {
		String literalKey = kind.id + "|" + TextNormalizer.normalizeKey(source);
		boolean ok = store.putUser(literalKey, kind.id, source, translation);
		if (ok) store.removeMissing(kind.id, TextNormalizer.normalizeKey(source));
		if (ok) {
			Consumer<Event> l = listener;
			if (l != null) { try { l.accept(new Event(kind, source, translation, Origin.USER)); } catch (Exception ignored) { } }
		}
		return ok;
	}

	/** Перевод для показа человеку: для auto подставляет числа/термины обратно из плейсхолдеров. */
	public String displayTranslation(ru.skytranslate.core.cache.StoredTranslation t) {
		if (t == null) return "";
		if (t.isUser()) return t.translation();
		try {
			TranslationKind kind = TranslationKind.fromId(t.kind());
			MaskedText m = maskFor(kind, t.sourceText());
			String r = m.restore(t.translation());
			return r == null || r.isBlank() ? t.translation() : r;
		} catch (Throwable ignored) {
			return t.translation();
		}
	}

	/** Удалить и ручную правку, и auto для строки (полный сброс). */
	public boolean deleteEntry(TranslationKind kind, String source) {
		String literalKey = kind.id + "|" + TextNormalizer.normalizeKey(source);
		MaskedText mask = maskFor(kind, source);
		String llmKey = kind.id + "|v" + CACHE_VERSION + "|" + TextNormalizer.normalizeKey(mask.masked);
		boolean a = store.delete(literalKey);
		boolean b = store.delete(llmKey);
		return a || b;
	}

	/** Удалить ручную правку/auto для строки (возврат к базе). */
	public boolean forget(TranslationKind kind, String source) {
		String literalKey = kind.id + "|" + TextNormalizer.normalizeKey(source);
		StoredTranslation u = store.getUser(literalKey);
		if (u != null) return store.delete(literalKey);
		// auto ищем по llmKey
		MaskedText mask = maskFor(kind, source);
		String llmKey = kind.id + "|v" + CACHE_VERSION + "|" + TextNormalizer.normalizeKey(mask.masked);
		return store.delete(llmKey);
	}

	public String statusSummary() {
		long[] u = store.usageToday();
		return "Нейросеть: " + (llmUsable() ? "готова" : (config.llmEnabled ? (llm.isConfigured() ? (budgetExceeded ? "лимит исчерпан" : "недоступна") : "нет ключа") : "выключена"))
				+ " • запросов сегодня: " + u[0] + " • токенов: " + (u[1] + u[2])
				+ " • кэш: " + store.count() + " • непереведённых: " + store.missingCount()
				+ (lastError.isBlank() ? "" : " • ошибка: " + lastError);
	}

	public void close() {
		executor.shutdownNow();
	}
}
