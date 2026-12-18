package ru.skytranslate.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;
import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.service.ChatBatchPolicy;
import ru.skytranslate.core.service.ChatClassifier;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.service.TranslationService;
import ru.skytranslate.core.text.TextNormalizer;
import ru.skytranslate.mixin.ChatComponentAccessor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Чат: переводит NPC/квесты/системные (игроков — по режиму), заменяет сообщения в ChatComponent,
 * показывает оригинал в hover только при зажатом Alt.
 */
public final class ChatManager {
	private final SkyTranslateClient client;
	private final TranslationService service;
	private final Map<String, Tracked> tracked = new ConcurrentHashMap<>();
	private final List<Pending> pending = new CopyOnWriteArrayList<>();
	private final Map<String, Deque<String>> npcHistory = new ConcurrentHashMap<>();
	/** Очередь системных сообщений/чата игроков для объединения в один LLM-запрос. */
	private final List<QueuedChat> chatQueue = new ArrayList<>();
	/** HOVER-режим: оригинал сообщения + перевод в hover (не заменяет текст). */
	private final Map<String, HoverTracked> hoverTracked = new ConcurrentHashMap<>();
	private volatile boolean altDown = false;
	private volatile boolean accessorBroken = false;

	private record Tracked(String originalFull, String translatedFull, Component originalComponent) {}
	private record Pending(String originalFull, String bodyText, String prefix, boolean hoverOnly) {}
	private record HoverTracked(String originalFull, String translation) {}
	private record QueuedChat(long at, String plain, String body, String prefix, boolean hoverOnly, TranslationKind kind) {}

	public ChatManager(SkyTranslateClient client) {
		this.client = client;
		this.service = client.service();
	}

	/** Вызывается из Fabric ClientReceiveMessageEvents.MODIFY_GAME. */
	public Component onMessage(Component message, boolean overlay) {
		if (message == null || overlay || client == null || !client.ready() || !client.active()) return message;
		var grp = client.config().groups;
		if (grp == null) return message;
		try {
			String plain = TextNormalizer.clean(message.getString());
			if (plain.isBlank()) return message;
			// Анонсы входа игроков в лобби не переводим (и не отправляем в LLM).
			if (ChatClassifier.isLobbyJoin(plain)) return message;
			ChatClassifier.Parts p = ChatClassifier.classify(plain);
			boolean hoverOnly = false;
			if (p.kind() == ChatClassifier.ChatKind.PLAYER && !grp.playerMessages) return message;
			if (p.kind() == ChatClassifier.ChatKind.SYSTEM && !grp.systemMessages) return message;
			if ((p.kind() == ChatClassifier.ChatKind.NPC || p.kind() == ChatClassifier.ChatKind.QUEST) && !grp.npcDialogue) return message;
			if (p.body() == null || p.body().isBlank()) return message;
			TranslationKind kind = switch (p.kind()) {
				case NPC -> TranslationKind.CHAT_NPC;
				case QUEST -> TranslationKind.QUEST;
				case PLAYER -> TranslationKind.PLAYER_CHAT;
				case SYSTEM -> TranslationKind.CHAT_SYSTEM;
			};
			// Системный чат и сообщения игроков копим коротким окном: пачка строк уходит одним запросом.
			// NPC/квесты переводим сразу — им нужен контекст предыдущих реплик NPC.
			if (kind == TranslationKind.CHAT_SYSTEM || kind == TranslationKind.PLAYER_CHAT) {
				enqueueChat(plain, p.body(), p.prefix(), hoverOnly, kind);
				return message;
			}
			String context = context(p);
			TranslationService.Result r = service.translateBatch(List.of(new TranslationService.Query(kind, p.body())), context, "chat", null).get(0);
			if (r == null || r.pending()) {
				pending.add(new Pending(plain, p.body(), p.prefix(), hoverOnly));
				if (pending.size() > 256) pending.remove(0);
				return message;
			}
			if (!r.translated() || r.text() == null || r.text().isBlank()) return message;
			if (hoverOnly) {
				Component hov = Component.literal(r.text());
				hoverTracked.put(plain, new HoverTracked(plain, r.text()));
				if (hoverTracked.size() > 2000) hoverTracked.clear();
				return ComponentTranslator.withHover(message, hov);
			}
			String full = p.prefix() + r.text();
			if (full.equals(plain)) return message;
			Component translated = ComponentTranslator.rebuild(message, full, true, AltState.down() ? message : null);
			if (client.config().debug) SkyTranslateMod.LOGGER.info("Chat ready debug: '{}' -> '{}'\n  before={}\n  after={}", plain, full, ComponentTranslator.describe(message), ComponentTranslator.describe(translated));
			tracked.put(full, new Tracked(plain, full, message));
			if (tracked.size() > 4000) tracked.clear();
			return translated;
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Chat translation failed: {}", t.toString());
			return message;
		}
	}

	private void enqueueChat(String plain, String body, String prefix, boolean hoverOnly, TranslationKind kind) {
		chatQueue.add(new QueuedChat(System.currentTimeMillis(), plain, body, prefix, hoverOnly, kind));
		pending.add(new Pending(plain, body, prefix, hoverOnly));
		if (pending.size() > 256) pending.remove(0);
		if (chatQueue.size() > 64) chatQueue.remove(0);
	}

	/** Отправить накопленную пачку чата одним запросом, когда наступило окно тишины/максимальное ожидание. */
	private void flushChatQueue() {
		if (chatQueue.isEmpty() || !client.ready()) return;
		// Защита от гонки: тумблер сообщений игроков могли выключить, пока пачка ждала отправки.
		var groups = client.config() == null ? null : client.config().groups;
		if (groups == null) return;
		if (!groups.playerMessages && chatQueue.stream().anyMatch(q -> q.kind() == TranslationKind.PLAYER_CHAT)) {
			chatQueue.removeIf(q -> q.kind() == TranslationKind.PLAYER_CHAT);
			if (chatQueue.isEmpty()) return;
		}
		long now = System.currentTimeMillis();
		long oldest = chatQueue.get(0).at();
		long newest = chatQueue.get(chatQueue.size() - 1).at();
		if (!ChatBatchPolicy.shouldFlush(oldest, newest, chatQueue.size(), now)) return;
		List<QueuedChat> batch = new ArrayList<>(chatQueue);
		chatQueue.clear();
		List<TranslationService.Query> queries = new ArrayList<>(batch.size());
		for (QueuedChat q : batch) queries.add(new TranslationService.Query(q.kind(), q.body()));
		List<TranslationService.Result> results;
		try {
			results = service.translateBatch(queries, "Hypixel SkyBlock chat", "chat", null);
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Chat batch failed: {}", t.toString());
			return;
		}
		int ready = 0, waiting = 0;
		for (int i = 0; i < batch.size() && i < results.size(); i++) {
			QueuedChat q = batch.get(i);
			TranslationService.Result r = results.get(i);
			if (r == null) continue;
			if (r.pending()) { waiting++; continue; }
			if (!r.translated() || r.text() == null || r.text().isBlank()) {
				for (Pending p : pending) if (q.body().equals(p.bodyText())) { pending.remove(p); break; }
				continue;
			}
			ready++;
			applyEvent(new TranslationService.Event(q.kind(), q.body(), r.text(), r.origin()));
		}
		if (client.config().debug) SkyTranslateMod.LOGGER.info("Chat batch: {} messages -> {} ready, {} waiting", batch.size(), ready, waiting);
	}

	/**
	 * Контекст для перевода реплики NPC: по умолчанию (вкладки «Чат» больше нет) отправляется
	 * весь накопленный диалог с текущим NPC, без прежнего ограничения в 8 реплик. Ограничение 200
	 * строк оставлено только как страховка от бесконечного роста памяти за очень долгую сессию.
	 */
	private String context(ChatClassifier.Parts p) {
		if (p.kind() == ChatClassifier.ChatKind.NPC && p.npcName() != null && !p.npcName().isBlank()) {
			Deque<String> dq = npcHistory.computeIfAbsent(p.npcName(), k -> new ArrayDeque<>());
			StringBuilder b = new StringBuilder("Предыдущие реплики NPC ").append(p.npcName()).append(":\n");
			for (String s : dq) b.append("- ").append(s).append('\n');
			dq.addLast(p.body());
			while (dq.size() > 200) dq.removeFirst();
			return b.toString();
		}
		return "Hypixel SkyBlock chat, тип: " + p.kind();
	}

	/** Событие LLM приходит из фонового потока — переносим в главный. */
	public void onEvent(TranslationService.Event ev) {
		if (ev == null || ev.kind() == null) return;
		if (ev.kind() != TranslationKind.CHAT_NPC && ev.kind() != TranslationKind.CHAT_SYSTEM
				&& ev.kind() != TranslationKind.QUEST && ev.kind() != TranslationKind.PLAYER_CHAT) return;
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null) return;
			mc.execute(() -> applyEvent(ev));
		} catch (Throwable ignored) { }
	}

	private void applyEvent(TranslationService.Event ev) {
		if (client == null || !client.ready()) return;
		var groups = client.config() == null ? null : client.config().groups;
		if (ev.kind() == TranslationKind.PLAYER_CHAT && (groups == null || !groups.playerMessages)) return;
		List<Pending> hits = new ArrayList<>();
		for (Pending p : pending) if (p.bodyText().equals(ev.sourceText())) hits.add(p);
		if (hits.isEmpty()) return;
		pending.removeAll(hits);
		try {
			ChatComponent chat = Minecraft.getInstance().gui.hud.getChat();
			if (chat == null) return;
			ChatComponentAccessor acc = (ChatComponentAccessor) (Object) chat;
			List<GuiMessage> list = acc.skytranslate$allMessages();
			boolean changed = false;
			for (Pending p : hits) {
				for (int i = list.size() - 1; i >= 0; i--) {
					GuiMessage msg = list.get(i);
					if (!TextNormalizer.clean(msg.content().getString()).equals(p.originalFull())) continue;
					if (p.hoverOnly()) {
						Component tr = ComponentTranslator.withHover(msg.content(), Component.literal(ev.translation()));
						list.set(i, new GuiMessage(msg.addedTime(), tr, msg.signature(), msg.source(), msg.tag()));
						hoverTracked.put(p.originalFull(), new HoverTracked(p.originalFull(), ev.translation()));
						changed = true;
						if (client.config().debug) SkyTranslateMod.LOGGER.info("Chat HOVER debug: '{}' -> '{}'; orig runs={}", p.originalFull(), ev.translation(), ComponentTranslator.describe(msg.content()));
						break;
					}
					String full = p.prefix() + ev.translation();
					if (full.equals(p.originalFull())) continue;
					Component tr = ComponentTranslator.rebuild(msg.content(), full, true, altDown ? msg.content() : null);
					list.set(i, new GuiMessage(msg.addedTime(), tr, msg.signature(), msg.source(), msg.tag()));
					tracked.put(full, new Tracked(p.originalFull(), full, msg.content()));
					changed = true;
					if (client.config().debug) SkyTranslateMod.LOGGER.info("Chat async debug: '{}' -> '{}'\n  before={}\n  after={}", p.originalFull(), full, ComponentTranslator.describe(msg.content()), ComponentTranslator.describe(tr));
					break; // одна pending-запись -> одно последнее подходящее сообщение
				}
			}
			if (changed) acc.skytranslate$refresh();
		} catch (Throwable t) {
			if (!accessorBroken) {
				accessorBroken = true;
				SkyTranslateMod.LOGGER.warn("Chat accessor failed; dynamic chat updates disabled: {}", t.toString());
			}
		}
	}

	/** Вызывать каждый клиентский тик: переключает hover оригинала при изменении Alt. */
	public void tick() {
		if (client.ready()) flushChatQueue();
		if (!client.ready()) return;
		boolean now = AltState.down();
		if (now == altDown) return;
		altDown = now;
		if (accessorBroken) return;
		try {
			ChatComponent chat = Minecraft.getInstance().gui.hud.getChat();
			if (chat == null) return;
			ChatComponentAccessor acc = (ChatComponentAccessor) (Object) chat;
			List<GuiMessage> list = acc.skytranslate$allMessages();
			boolean changed = false;
			int matched = 0;
			for (int i = 0; i < list.size(); i++) {
				GuiMessage msg = list.get(i);
				String plain = TextNormalizer.clean(msg.content().getString());
				Tracked t = tracked.get(plain);
				if (t == null) continue;
				matched++;
				Component newContent = ComponentTranslator.rebuild(t.originalComponent, t.translatedFull, true, now ? t.originalComponent : null);
				list.set(i, new GuiMessage(msg.addedTime(), newContent, msg.signature(), msg.source(), msg.tag()));
				changed = true;
			}
			if (changed) acc.skytranslate$refresh();
		} catch (Throwable t) {
			if (!accessorBroken) {
				accessorBroken = true;
				SkyTranslateMod.LOGGER.warn("Chat Alt-hover failed: {}", t.toString());
			}
		}
	}

	public boolean altDown() { return altDown; }
	public boolean accessorBroken() { return accessorBroken; }
}
