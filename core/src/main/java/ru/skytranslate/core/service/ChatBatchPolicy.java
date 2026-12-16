package ru.skytranslate.core.service;

/**
 * Политика объединения чат-сообщений в один LLM-запрос.
 * Сообщения, пришедшие «пачкой» (анонсы Watchdog, серия системных строк), ждём короткое окно тишины,
 * но не дольше maxWait; одиночное сообщение уходит после quietMs. Это режет фиксированную стоимость
 * системного промпта: 4 строки одним запросом дешевле, чем 4 запроса по 750 prompt-токенов.
 */
public final class ChatBatchPolicy {
	/** Сколько ждать тишины после последнего сообщения, мс. */
	public static final long QUIET_MS = 220;
	/** Максимальное ожидание первого сообщения пачки, мс. */
	public static final long MAX_WAIT_MS = 800;
	/** Максимум сообщений в одном запросе. */
	public static final int MAX_BATCH = 12;

	private ChatBatchPolicy() {}

	/**
	 * @param oldestAt время первого сообщения в очереди
	 * @param newestAt время последнего сообщения в очереди
	 * @param size     сколько сообщений в очереди
	 * @param now      текущее время
	 */
	public static boolean shouldFlush(long oldestAt, long newestAt, int size, long now) {
		if (size <= 0) return false;
		if (size >= MAX_BATCH) return true;
		if (now - oldestAt >= MAX_WAIT_MS) return true;
		return now - newestAt >= QUIET_MS;
	}
}
