package ru.skytranslate.core.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChatBatchPolicyTest {
	@Test
	void singleMessageWaitsForQuietWindow() {
		long t = 1000;
		assertFalse(ChatBatchPolicy.shouldFlush(t, t, 1, t));
		assertFalse(ChatBatchPolicy.shouldFlush(t, t, 1, t + ChatBatchPolicy.QUIET_MS - 1));
		assertTrue(ChatBatchPolicy.shouldFlush(t, t, 1, t + ChatBatchPolicy.QUIET_MS));
	}

	@Test
	void burstIsGroupedWhileMessagesKeepComing() {
		long first = 1000;
		// Сообщения каждые 100 мс: тишины нет, но maxWait срабатывает и отправляет пачку целиком.
		assertFalse(ChatBatchPolicy.shouldFlush(first, first + 300, 4, first + 310));
		assertTrue(ChatBatchPolicy.shouldFlush(first, first + 700, 8, first + ChatBatchPolicy.MAX_WAIT_MS));
	}

	@Test
	void maxBatchFlushesImmediately() {
		long t = 5000;
		assertTrue(ChatBatchPolicy.shouldFlush(t, t, ChatBatchPolicy.MAX_BATCH, t));
		assertFalse(ChatBatchPolicy.shouldFlush(t, t, 0, t + 10_000));
	}
}
