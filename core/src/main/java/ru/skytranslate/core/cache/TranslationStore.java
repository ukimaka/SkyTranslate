package ru.skytranslate.core.cache;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.skytranslate.core.data.UserGlossaryTerm;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SQLite-хранилище: auto/ручные переводы, непереведённое, расход токенов, метаданные.
 * Чтения — из памяти; записи — синхронно через один writer-lock (мод вызывает из фоновых потоков).
 */
public final class TranslationStore implements AutoCloseable {
	private final Path dbPath;
	private final Connection conn;
	private final Map<String, StoredTranslation> memory = new ConcurrentHashMap<>();
	private final Map<String, UserGlossaryTerm> userGlossary = new ConcurrentHashMap<>();
	private final Object writeLock = new Object();
	private boolean closed;

	public TranslationStore(Path dbPath, Path nativeDir) throws SQLException, IOException {
		this.dbPath = dbPath;
		if (nativeDir != null) {
			Files.createDirectories(nativeDir);
			System.setProperty("org.sqlite.tmpdir", nativeDir.toAbsolutePath().toString());
		}
		Files.createDirectories(dbPath.toAbsolutePath().getParent());
		this.conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
		try (Statement st = conn.createStatement()) {
			st.execute("PRAGMA journal_mode=WAL");
			st.execute("PRAGMA synchronous=NORMAL");
			st.execute("PRAGMA busy_timeout=5000");
			st.execute("PRAGMA foreign_keys=ON");
			st.execute("""
				CREATE TABLE IF NOT EXISTS translations (
					cache_key TEXT PRIMARY KEY,
					kind TEXT NOT NULL,
					source_text TEXT NOT NULL,
					normalized TEXT NOT NULL,
					translation TEXT NOT NULL,
					source TEXT NOT NULL,
					status TEXT NOT NULL,
					context TEXT,
					model TEXT,
					prompt_hash TEXT,
					created_at INTEGER NOT NULL,
					updated_at INTEGER NOT NULL,
					hits INTEGER NOT NULL DEFAULT 0
				)""");
			st.execute("CREATE INDEX IF NOT EXISTS idx_translations_kind ON translations(kind)");
			st.execute("CREATE INDEX IF NOT EXISTS idx_translations_source ON translations(source)");
			st.execute("""
				CREATE TABLE IF NOT EXISTS missing (
					normalized_key TEXT PRIMARY KEY,
					kind TEXT NOT NULL,
					source_text TEXT NOT NULL,
					normalized TEXT NOT NULL,
					surface TEXT,
					count INTEGER NOT NULL DEFAULT 1,
					first_seen INTEGER NOT NULL,
					last_seen INTEGER NOT NULL
				)""");
			st.execute("""
				CREATE TABLE IF NOT EXISTS usage (
					day TEXT PRIMARY KEY,
					requests INTEGER NOT NULL DEFAULT 0,
					prompt_tokens INTEGER NOT NULL DEFAULT 0,
					completion_tokens INTEGER NOT NULL DEFAULT 0
				)""");
			st.execute("CREATE TABLE IF NOT EXISTS llm_requests (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, kinds TEXT, items INTEGER NOT NULL DEFAULT 0, prompt_tokens INTEGER NOT NULL DEFAULT 0, completion_tokens INTEGER NOT NULL DEFAULT 0, sys_chars INTEGER NOT NULL DEFAULT 0, ctx_chars INTEGER NOT NULL DEFAULT 0, ms INTEGER NOT NULL DEFAULT 0)");
			st.execute("CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
			st.execute("CREATE TABLE IF NOT EXISTS wiki_pages (title_key TEXT PRIMARY KEY, title TEXT NOT NULL, extract TEXT NOT NULL, url TEXT NOT NULL, fetched_at INTEGER NOT NULL)");
			st.execute("CREATE TABLE IF NOT EXISTS wiki_search (query_key TEXT PRIMARY KEY, results_json TEXT NOT NULL, fetched_at INTEGER NOT NULL)");
			st.execute("CREATE TABLE IF NOT EXISTS glossary_user (term_key TEXT PRIMARY KEY, term_en TEXT NOT NULL, term_ru TEXT NOT NULL, keep INTEGER NOT NULL DEFAULT 0, notes TEXT, updated_at INTEGER NOT NULL)");
		}
		loadAll();
		loadUserGlossary();
	}

	private void loadUserGlossary() {
		try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT term_en, term_ru, keep, notes FROM glossary_user")) {
			while (rs.next()) {
				UserGlossaryTerm t = new UserGlossaryTerm(rs.getString(1), rs.getString(2), rs.getInt(3) != 0, rs.getString(4));
				if (!t.termEn().isBlank()) userGlossary.put(t.termEn().toLowerCase(Locale.ROOT), t);
			}
		} catch (SQLException ignored) { }
	}

	public List<UserGlossaryTerm> userGlossaryAll() {
		List<UserGlossaryTerm> out = new ArrayList<>(userGlossary.values());
		out.sort(Comparator.comparing(t -> t.termEn().toLowerCase(Locale.ROOT)));
		return out;
	}

	public UserGlossaryTerm userGlossaryGet(String termEn) {
		if (termEn == null) return null;
		return userGlossary.get(termEn.trim().toLowerCase(Locale.ROOT));
	}

	public synchronized boolean putUserGlossary(UserGlossaryTerm t) {
		if (t == null || t.termEn().isBlank()) return false;
		String key = t.termEn().toLowerCase(Locale.ROOT);
		long now = System.currentTimeMillis() / 1000L;
		synchronized (writeLock) {
			try (PreparedStatement ps = conn.prepareStatement("INSERT INTO glossary_user(term_key,term_en,term_ru,keep,notes,updated_at) VALUES(?,?,?,?,?,?) ON CONFLICT(term_key) DO UPDATE SET term_en=excluded.term_en, term_ru=excluded.term_ru, keep=excluded.keep, notes=excluded.notes, updated_at=excluded.updated_at")) {
				ps.setString(1, key);
				ps.setString(2, t.termEn());
				ps.setString(3, t.termRu());
				ps.setInt(4, t.keep() ? 1 : 0);
				ps.setString(5, t.notes());
				ps.setLong(6, now);
				ps.executeUpdate();
				userGlossary.put(key, t);
				return true;
			} catch (SQLException e) {
				return false;
			}
		}
	}

	public synchronized boolean deleteUserGlossary(String termEn) {
		if (termEn == null) return false;
		String key = termEn.trim().toLowerCase(Locale.ROOT);
		synchronized (writeLock) {
			try (PreparedStatement ps = conn.prepareStatement("DELETE FROM glossary_user WHERE term_key=?")) {
				ps.setString(1, key);
				boolean ok = ps.executeUpdate() > 0;
				userGlossary.remove(key);
				return ok;
			} catch (SQLException e) {
				return false;
			}
		}
	}

	private void loadAll() throws SQLException {
		try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT * FROM translations")) {
			while (rs.next()) {
				StoredTranslation t = new StoredTranslation(
						rs.getString("cache_key"), rs.getString("kind"), rs.getString("source_text"),
						rs.getString("normalized"), rs.getString("translation"), rs.getString("source"),
						rs.getString("status"), rs.getString("context"), rs.getString("model"),
						rs.getString("prompt_hash"), rs.getLong("updated_at"));
				memory.put(t.cacheKey(), t);
			}
		}
	}

	public StoredTranslation get(String cacheKey) { return cacheKey == null ? null : memory.get(cacheKey); }

	public StoredTranslation getUser(String literalKey) {
		StoredTranslation t = memory.get(literalKey);
		return t != null && t.isUser() ? t : null;
	}

	public StoredTranslation getAny(String literalKey, String llmKey) {
		StoredTranslation u = getUser(literalKey);
		if (u != null) return u;
		StoredTranslation t = memory.get(llmKey);
		return t != null && !t.isUser() ? t : null;
	}

	public record ImportResult(int users, int autos, int skipped, String error) {}

	/** Экспорт кэша (auto + ручные правки) в JSON для бэкапа/переноса. */
	public synchronized int exportCacheJson(Path file) throws IOException {
		JsonObject root = new JsonObject();
		root.addProperty("format", 1);
		root.addProperty("exported_at", System.currentTimeMillis() / 1000L);
		root.addProperty("kind", "skytranslate-cache");
		JsonArray arr = new JsonArray();
		for (StoredTranslation t : all()) {
			JsonObject o = new JsonObject();
			o.addProperty("cache_key", t.cacheKey());
			o.addProperty("kind", t.kind());
			o.addProperty("source_text", t.sourceText());
			o.addProperty("normalized", t.normalized());
			o.addProperty("translation", t.translation());
			o.addProperty("source", t.source());
			o.addProperty("status", t.status());
			o.addProperty("context", t.context());
			o.addProperty("model", t.model());
			o.addProperty("prompt_hash", t.promptHash());
			o.addProperty("updated_at", t.updatedAt());
			arr.add(o);
		}
		root.add("entries", arr);
		Files.createDirectories(file.toAbsolutePath().getParent());
		Files.writeString(file, new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root), StandardCharsets.UTF_8);
		return arr.size();
	}

	/** Импорт JSON-кэша: USER перекрывает всё; LLM не перекрывает USER для той же строки. */
	public synchronized ImportResult importCacheJson(Path file) throws IOException {
		if (file == null || !Files.isRegularFile(file)) return new ImportResult(0, 0, 0, "Файл не найден: " + file);
		if (Files.size(file) > 32L * 1024 * 1024) return new ImportResult(0, 0, 0, "Файл слишком большой (>32 МБ)");
		String text = Files.readString(file, StandardCharsets.UTF_8);
		JsonArray arr;
		try {
			JsonElement root = JsonParser.parseString(text);
			if (root.isJsonArray()) arr = root.getAsJsonArray();
			else if (root.isJsonObject() && root.getAsJsonObject().has("entries") && root.getAsJsonObject().get("entries").isJsonArray()) arr = root.getAsJsonObject().getAsJsonArray("entries");
			else return new ImportResult(0, 0, 0, "Неверный формат: ожидается объект entries или массив");
		} catch (Exception e) {
			return new ImportResult(0, 0, 0, "Некорректный JSON: " + e.getMessage());
		}
		int users = 0, autos = 0, skipped = 0;
		int limit = Math.min(arr.size(), 200_000);
		if (arr.size() > limit) skipped += arr.size() - limit;
		for (int i = 0; i < limit; i++) {
			try {
				if (!arr.get(i).isJsonObject()) { skipped++; continue; }
				JsonObject o = arr.get(i).getAsJsonObject();
				String key = str(o, "cache_key");
				String kind = str(o, "kind");
				String sourceText = str(o, "source_text");
				String translation = str(o, "translation");
				String source = str(o, "source").toUpperCase(Locale.ROOT);
				if (key.isBlank() || kind.isBlank() || sourceText.isBlank() || translation.isBlank()) { skipped++; continue; }
				if (!source.equals("USER") && !source.equals("LLM")) { skipped++; continue; }
				boolean user = source.equals("USER");
				String normalized = str(o, "normalized");
				if (normalized.isBlank()) normalized = ru.skytranslate.core.text.TextNormalizer.normalizeKey(sourceText);
				String status = str(o, "status");
				if (status.isBlank()) status = user ? "MANUAL" : "AUTO";
				String ctx = str(o, "context");
				String model = str(o, "model");
				String hash = str(o, "prompt_hash");
				long updated = o.has("updated_at") && o.get("updated_at").isJsonPrimitive() ? o.get("updated_at").getAsLong() : System.currentTimeMillis() / 1000L;
				if (!user) {
					// auto не должен перекрывать ручную правку той же строки
					boolean userExists = false;
					for (StoredTranslation t : memory.values()) {
						if (t.isUser() && t.kind().equals(kind) && t.sourceText().equals(sourceText)) { userExists = true; break; }
					}
					if (userExists) { skipped++; continue; }
				}
				StoredTranslation t = new StoredTranslation(key, kind, sourceText, normalized, translation, source, status, ctx.isBlank() ? "" : ctx, model.isBlank() ? "" : model, hash.isBlank() ? "" : hash, updated);
				if (putRaw(t)) { if (user) users++; else autos++; } else skipped++;
			} catch (Exception e) { skipped++; }
		}
		return new ImportResult(users, autos, skipped, "");
	}

	private static String str(JsonObject o, String key) {
		if (o == null || !o.has(key) || o.get(key).isJsonNull() || !o.get(key).isJsonPrimitive()) return "";
		try { return o.get(key).getAsString(); } catch (Exception e) { return ""; }
	}

	private synchronized boolean putRaw(StoredTranslation t) {
		long now = System.currentTimeMillis() / 1000L;
		try {
			synchronized (writeLock) {
			try (PreparedStatement ps = conn.prepareStatement("""
					INSERT INTO translations(cache_key, kind, source_text, normalized, translation, source, status, context, model, prompt_hash, created_at, updated_at, hits)
					VALUES(?,?,?,?,?,?,?,?,?,?,?,?,0)
					ON CONFLICT(cache_key) DO UPDATE SET kind=excluded.kind, source_text=excluded.source_text, normalized=excluded.normalized,
						translation=excluded.translation, source=excluded.source, status=excluded.status, context=excluded.context,
						model=excluded.model, prompt_hash=excluded.prompt_hash, updated_at=excluded.updated_at
					""")) {
				ps.setString(1, t.cacheKey());
				ps.setString(2, t.kind());
				ps.setString(3, t.sourceText());
				ps.setString(4, t.normalized());
				ps.setString(5, t.translation());
				ps.setString(6, t.source());
				ps.setString(7, t.status());
				ps.setString(8, t.context());
				ps.setString(9, t.model());
				ps.setString(10, t.promptHash());
				ps.setLong(11, t.updatedAt() > 0 ? t.updatedAt() : now);
				ps.setLong(12, now);
				ps.executeUpdate();
			}
			memory.put(t.cacheKey(), new StoredTranslation(t.cacheKey(), t.kind(), t.sourceText(), t.normalized(), t.translation(), t.source(), t.status(), t.context(), t.model(), t.promptHash(), t.updatedAt() > 0 ? t.updatedAt() : now));
			return true;
			}
		} catch (SQLException e) {
			return false;
		}
	}

	/** Сохранить перевод LLM; ручную правку не перезаписывает. */
	public synchronized boolean putLlm(String cacheKey, String kind, String sourceText, String normalized,
			String translation, String context, String model, String promptHash) {
		if (translation == null || translation.isBlank()) return false;
		StoredTranslation old = memory.get(cacheKey);
		if (old != null && old.isUser()) return false;
		long now = System.currentTimeMillis() / 1000L;
		try {
			try (PreparedStatement ps = conn.prepareStatement("""
					INSERT INTO translations(cache_key, kind, source_text, normalized, translation, source, status, context, model, prompt_hash, created_at, updated_at, hits)
					VALUES(?,?,?,?,?,'LLM','AUTO',?,?,?,?,?,0)
					ON CONFLICT(cache_key) DO UPDATE SET translation=excluded.translation, source='LLM', status='AUTO',
						context=excluded.context, model=excluded.model, prompt_hash=excluded.prompt_hash, updated_at=excluded.updated_at
					""")) {
				ps.setString(1, cacheKey);
				ps.setString(2, kind);
				ps.setString(3, sourceText);
				ps.setString(4, normalized);
				ps.setString(5, translation);
				ps.setString(6, context);
				ps.setString(7, model);
				ps.setString(8, promptHash);
				ps.setLong(9, now);
				ps.setLong(10, now);
				ps.executeUpdate();
			}
			memory.put(cacheKey, new StoredTranslation(cacheKey, kind, sourceText, normalized, translation, "LLM", "AUTO", context, model, promptHash, now));
			return true;
		} catch (SQLException e) {
			return false;
		}
	}

	/** Ручная правка игрока: перекрывает и базу, и auto. */
	public synchronized boolean putUser(String literalKey, String kind, String sourceText, String translation) {
		if (translation == null || translation.isBlank()) return false;
		long now = System.currentTimeMillis() / 1000L;
		try {
			try (PreparedStatement ps = conn.prepareStatement("""
					INSERT INTO translations(cache_key, kind, source_text, normalized, translation, source, status, context, model, prompt_hash, created_at, updated_at, hits)
					VALUES(?,?,?,?,?,'USER','MANUAL',NULL,NULL,NULL,?,?,0)
					ON CONFLICT(cache_key) DO UPDATE SET translation=excluded.translation, source='USER', status='MANUAL', updated_at=excluded.updated_at
					""")) {
				ps.setString(1, literalKey);
				ps.setString(2, kind);
				ps.setString(3, sourceText);
				ps.setString(4, sourceText);
				ps.setString(5, translation);
				ps.setLong(6, now);
				ps.setLong(7, now);
				ps.executeUpdate();
			}
			memory.put(literalKey, new StoredTranslation(literalKey, kind, sourceText, sourceText, translation, "USER", "MANUAL", null, null, null, now));
			return true;
		} catch (SQLException e) {
			return false;
		}
	}

	public synchronized boolean delete(String cacheKey) {
		StoredTranslation t = memory.get(cacheKey);
		if (t == null || "BASE".equals(t.source())) return false;
		try (PreparedStatement ps = conn.prepareStatement("DELETE FROM translations WHERE cache_key=?")) {
			ps.setString(1, cacheKey);
			ps.executeUpdate();
			memory.remove(cacheKey);
			return true;
		} catch (SQLException e) {
			return false;
		}
	}

	public List<StoredTranslation> all() {
		List<StoredTranslation> list = new ArrayList<>(memory.values());
		list.sort(Comparator.comparingLong(StoredTranslation::updatedAt).reversed());
		return list;
	}

	public List<StoredTranslation> search(String query, int limit) {
		String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
		List<StoredTranslation> out = new ArrayList<>();
		for (StoredTranslation t : memory.values()) {
			if (q.isEmpty() || t.sourceText().toLowerCase(Locale.ROOT).contains(q) || t.translation().toLowerCase(Locale.ROOT).contains(q)) {
				out.add(t);
			}
		}
		out.sort(Comparator.comparingLong(StoredTranslation::updatedAt).reversed());
		if (limit > 0 && out.size() > limit) return new ArrayList<>(out.subList(0, limit));
		return out;
	}

	/** Удалить старый кэш глубокого перевода (ключи deep|.../deep:v2:...); новый формат — deep:v3:.... */
	public synchronized int purgeLegacyDeep() {
		int n = 0;
		try (Statement st = conn.createStatement()) {
			n = st.executeUpdate("DELETE FROM translations WHERE source='LLM' AND kind='deep' AND cache_key NOT LIKE 'deep:v3:%'");
		} catch (SQLException e) {
			return 0;
		}
		if (n > 0) memory.entrySet().removeIf(e -> {
			StoredTranslation t = e.getValue();
			return t != null && !t.isUser() && "deep".equals(t.kind()) && t.cacheKey() != null && !t.cacheKey().startsWith("deep:v3:");
		});
		return n;
	}

	/** Удалить auto-переводы старых версий ключа (после смены контракта промпта); ручные правки не трогаются. */
	public synchronized int purgeAutoExceptVersion(String version) {
		String keep = "|v" + version + "|";
		int n = 0;
		try (PreparedStatement ps = conn.prepareStatement("DELETE FROM translations WHERE source='LLM' AND cache_key LIKE '%|v%|%' AND cache_key NOT LIKE ?")) {
			ps.setString(1, "%" + keep + "%");
			n = ps.executeUpdate();
		} catch (SQLException e) {
			return 0;
		}
		if (n > 0) {
			memory.entrySet().removeIf(e -> {
				StoredTranslation t = e.getValue();
				return t != null && !t.isUser() && t.cacheKey() != null && t.cacheKey().contains("|v") && !t.cacheKey().contains(keep);
			});
		}
		return n;
	}

	public synchronized int clearAuto() {
		int n = 0;
		try (Statement st = conn.createStatement()) {
			n = st.executeUpdate("DELETE FROM translations WHERE source='LLM'");
		} catch (SQLException ignored) { }
		memory.entrySet().removeIf(e -> !e.getValue().isUser());
		return n;
	}

	public int count() { return memory.size(); }

	public int countAuto() {
		int c = 0;
		for (StoredTranslation t : memory.values()) if (!t.isUser()) c++;
		return c;
	}

	public void recordMissing(String kind, String sourceText, String normalized, String surface) {
		if (normalized == null || normalized.isBlank()) return;
		long now = System.currentTimeMillis() / 1000L;
		String key = (kind == null ? "text" : kind) + "|" + normalized;
		synchronized (writeLock) {
			try {
				try (PreparedStatement ps = conn.prepareStatement("""
						INSERT INTO missing(normalized_key, kind, source_text, normalized, surface, count, first_seen, last_seen)
						VALUES(?,?,?,?,?,1,?,?)
						ON CONFLICT(normalized_key) DO UPDATE SET count=count+1, last_seen=excluded.last_seen,
							source_text=CASE WHEN excluded.source_text<>'' THEN excluded.source_text ELSE source_text END,
							surface=COALESCE(excluded.surface, surface)
						""")) {
					ps.setString(1, key);
					ps.setString(2, kind == null ? "text" : kind);
					ps.setString(3, sourceText == null ? "" : sourceText);
					ps.setString(4, normalized);
					ps.setString(5, surface);
					ps.setLong(6, now);
					ps.setLong(7, now);
					ps.executeUpdate();
				}
				// Ограничиваем размер: удаляем самые старые/редкие, если больше 50000.
				try (Statement st = conn.createStatement()) {
					st.executeUpdate("DELETE FROM missing WHERE normalized_key IN (SELECT normalized_key FROM missing ORDER BY last_seen ASC, count ASC LIMIT MAX(0, (SELECT COUNT(*) FROM missing)-50000))");
				}
			} catch (SQLException ignored) { }
		}
	}

	public List<MissingEntry> missing(int limit) {
		List<MissingEntry> out = new ArrayList<>();
		try (Statement st = conn.createStatement();
			 ResultSet rs = st.executeQuery("SELECT kind, source_text, normalized, surface, count, first_seen, last_seen FROM missing ORDER BY count DESC, last_seen DESC LIMIT " + Math.max(1, limit))) {
			while (rs.next()) {
				out.add(new MissingEntry(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getLong(6), rs.getLong(7)));
			}
		} catch (SQLException ignored) { }
		return out;
	}

	public int missingCount() {
		try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM missing")) {
			return rs.next() ? rs.getInt(1) : 0;
		} catch (SQLException e) { return 0; }
	}

	public synchronized void removeMissing(String kind, String normalized) {
		if (normalized == null || normalized.isBlank()) return;
		String key = (kind == null ? "text" : kind) + "|" + normalized;
		try (PreparedStatement ps = conn.prepareStatement("DELETE FROM missing WHERE normalized_key=?")) {
			ps.setString(1, key);
			ps.executeUpdate();
		} catch (SQLException ignored) { }
	}

	public void clearMissing() {
		synchronized (writeLock) {
			try (Statement st = conn.createStatement()) { st.executeUpdate("DELETE FROM missing"); } catch (SQLException ignored) { }
		}
	}

	/** Экспорт непереведённого в CSV с BOM (открывается в Excel). */
	public int exportMissing(Path file) throws IOException {
		List<MissingEntry> list = missing(50000);
		Files.createDirectories(file.toAbsolutePath().getParent());
		StringBuilder sb = new StringBuilder("\ufeffid,en,ru,status,kind,count,context\n");
		for (MissingEntry m : list) {
			sb.append(csv(m.normalized())).append(',').append(csv(m.sourceText())).append(",,")
					.append("TODO,").append(csv(m.kind())).append(',').append(m.count()).append(',')
					.append(csv(m.surface() == null ? "" : m.surface())).append('\n');
		}
		Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
		return list.size();
	}

	private static String csv(String s) {
		if (s == null) return "";
		if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) return '"' + s.replace("\"", "\"\"") + '"';
		return s;
	}

	public Map<String, long[]> usageAll() {
		Map<String, long[]> out = new java.util.TreeMap<>();
		try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT day, requests, prompt_tokens, completion_tokens FROM usage ORDER BY day")) {
			while (rs.next()) out.put(rs.getString(1), new long[]{rs.getLong(2), rs.getLong(3), rs.getLong(4)});
		} catch (SQLException ignored) { }
		return out;
	}

	/** Записать метрики одного LLM-запроса (без текстов) для замера стоимости и разбора, что ест токены. */
	public void logLlmRequest(String kinds, int items, int promptTokens, int completionTokens, int sysChars, int ctxChars, long ms) {
		synchronized (writeLock) {
			try (PreparedStatement ps = conn.prepareStatement("INSERT INTO llm_requests(ts,kinds,items,prompt_tokens,completion_tokens,sys_chars,ctx_chars,ms) VALUES(?,?,?,?,?,?,?,?)")) {
				ps.setLong(1, System.currentTimeMillis() / 1000L);
				ps.setString(2, kinds == null ? "" : kinds);
				ps.setInt(3, items);
				ps.setInt(4, promptTokens);
				ps.setInt(5, completionTokens);
				ps.setInt(6, sysChars);
				ps.setInt(7, ctxChars);
				ps.setLong(8, ms);
				ps.executeUpdate();
			} catch (SQLException ignored) { }
		}
	}

	public long[] usageToday() {
		String day = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE);
		try (PreparedStatement ps = conn.prepareStatement("SELECT requests, prompt_tokens, completion_tokens FROM usage WHERE day=?")) {
			ps.setString(1, day);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) return new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)};
			}
		} catch (SQLException ignored) { }
		return new long[]{0, 0, 0};
	}

	public synchronized void addUsage(int requests, int promptTokens, int completionTokens) {
		String day = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE);
		try (PreparedStatement ps = conn.prepareStatement("""
				INSERT INTO usage(day, requests, prompt_tokens, completion_tokens) VALUES(?,?,?,?)
				ON CONFLICT(day) DO UPDATE SET requests=requests+excluded.requests,
					prompt_tokens=prompt_tokens+excluded.prompt_tokens,
					completion_tokens=completion_tokens+excluded.completion_tokens
				""")) {
			ps.setString(1, day);
			ps.setInt(2, requests);
			ps.setInt(3, promptTokens);
			ps.setInt(4, completionTokens);
			ps.executeUpdate();
		} catch (SQLException ignored) { }
	}

	// --- Кэш вики (переживает перезапуск; тексты — недоверенные данные, используются только как контекст) ---

	public record WikiCached(String value, long fetchedAt) {}

	public WikiCached wikiSearchGet(String queryKey) {
		try (PreparedStatement ps = conn.prepareStatement("SELECT results_json, fetched_at FROM wiki_search WHERE query_key=?")) {
			ps.setString(1, queryKey);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) return new WikiCached(rs.getString(1), rs.getLong(2));
			}
		} catch (SQLException ignored) { }
		return null;
	}

	public synchronized void wikiSearchPut(String queryKey, String json) {
		synchronized (writeLock) {
			try (PreparedStatement ps = conn.prepareStatement("INSERT INTO wiki_search(query_key,results_json,fetched_at) VALUES(?,?,?) ON CONFLICT(query_key) DO UPDATE SET results_json=excluded.results_json, fetched_at=excluded.fetched_at")) {
				ps.setString(1, queryKey);
				ps.setString(2, json == null ? "[]" : json);
				ps.setLong(3, System.currentTimeMillis() / 1000L);
				ps.executeUpdate();
			} catch (SQLException ignored) { }
		}
	}

	public WikiCached wikiPageGet(String titleKey) {
		try (PreparedStatement ps = conn.prepareStatement("SELECT extract, fetched_at FROM wiki_pages WHERE title_key=?")) {
			ps.setString(1, titleKey);
			try (ResultSet rs = ps.executeQuery()) {
				if (rs.next()) return new WikiCached(rs.getString(1), rs.getLong(2));
			}
		} catch (SQLException ignored) { }
		return null;
	}

	public synchronized void wikiPagePut(String titleKey, String title, String extract, String url) {
		synchronized (writeLock) {
			try (PreparedStatement ps = conn.prepareStatement("INSERT INTO wiki_pages(title_key,title,extract,url,fetched_at) VALUES(?,?,?,?,?) ON CONFLICT(title_key) DO UPDATE SET title=excluded.title, extract=excluded.extract, url=excluded.url, fetched_at=excluded.fetched_at")) {
				ps.setString(1, titleKey);
				ps.setString(2, title == null ? "" : title);
				ps.setString(3, extract == null ? "" : extract);
				ps.setString(4, url == null ? "" : url);
				ps.setLong(5, System.currentTimeMillis() / 1000L);
				ps.executeUpdate();
			} catch (SQLException ignored) { }
		}
	}

	public String getMeta(String key) {
		try (PreparedStatement ps = conn.prepareStatement("SELECT value FROM meta WHERE key=?")) {
			ps.setString(1, key);
			try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
		} catch (SQLException e) { return null; }
	}

	public synchronized void setMeta(String key, String value) {
		try (PreparedStatement ps = conn.prepareStatement("INSERT INTO meta(key, value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")) {
			ps.setString(1, key);
			ps.setString(2, value == null ? "" : value);
			ps.executeUpdate();
		} catch (SQLException ignored) { }
	}

	/** Бэкап перед миграцией/обновлением базы. */
	public synchronized Path backup(Path backupsDir, String label) throws IOException, SQLException {
		Files.createDirectories(backupsDir);
		Path target = backupsDir.resolve("skytranslate-" + label + "-" + System.currentTimeMillis() + ".db");
		try (Statement st = conn.createStatement()) {
			st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
		}
		Files.copy(dbPath, target, StandardCopyOption.REPLACE_EXISTING);
		return target;
	}

	@Override
	public synchronized void close() {
		if (closed) return;
		closed = true;
		try { conn.close(); } catch (SQLException ignored) { }
	}
}
