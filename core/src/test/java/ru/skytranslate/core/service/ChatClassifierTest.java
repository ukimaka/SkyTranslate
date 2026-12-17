package ru.skytranslate.core.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatClassifierTest {
	@Test void npcDialoguePreservesName() {
		var p = ChatClassifier.classify("[NPC] Penelope: Happy mining!");
		assertEquals(ChatClassifier.ChatKind.NPC, p.kind());
		assertEquals("[NPC] Penelope: ", p.prefix());
		assertEquals("Happy mining!", p.body());
		assertEquals("Penelope", p.npcName());
	}
	@Test void objectiveIsQuest() {
		var p = ChatClassifier.classify("Objective: Claim the Stone Pickaxe from Lazy Miner");
		assertEquals(ChatClassifier.ChatKind.QUEST, p.kind());
		assertEquals("", p.prefix());
	}
	@Test void rankedPlayerChat() {
		var p = ChatClassifier.classify("[MVP+] SomePlayer: hello world");
		assertEquals(ChatClassifier.ChatKind.PLAYER, p.kind());
		assertEquals("[MVP+] SomePlayer: ", p.prefix());
		assertEquals("hello world", p.body());
	}
	@Test void guildChatPreservesChannelAndName() {
		var p = ChatClassifier.classify("Guild > [VIP] SomePlayer: hello");
		assertEquals(ChatClassifier.ChatKind.PLAYER, p.kind());
		assertEquals("Guild > [VIP] SomePlayer: ", p.prefix());
		assertEquals("hello", p.body());
	}
	@Test void systemMessagesAreSystem() {
		for (String s : new String[]{"You received 5 Coins!", "[Bazaar] Bought 3 items", "Warping...", "[SkyBlock] Something happened", "Saved screenshot as 2026-12-16_03.28.37.png"}) {
			assertEquals(ChatClassifier.ChatKind.SYSTEM, ChatClassifier.classify(s).kind(), s);
		}
	}
	@Test void lobbyJoinAnnouncementsAreSkipped() {
		for (String s : new String[]{
				"\u00a7b[MVP\u00a72+\u00a7b] honzagame\u00a7f \u00a76slid into the lobby!",
				"\u00a7b>\u00a7c>\u00a7a>\u00a7r \u00a76[MVP\u00a70++\u00a76] Velkri\u00a7f \u00a76slid into the lobby! \u00a7a<\u00a7c<\u00a7b<",
				"[MVP+] 0x800705b4 joined the lobby!",
				"SomePlayer entered the lobby!"}) {
			assertTrue(ChatClassifier.isLobbyJoin(s), s);
		}
		for (String s : new String[]{
				"[MVP+] Player: I slid into the lobby!",
				"[NPC] Penelope: Welcome to the lobby!",
				"Warping...",
				"[MVP+] Player: joined the lobby!",
				"[SkyBlock] A new lobby is opening!"}) {
			assertFalse(ChatClassifier.isLobbyJoin(s), s);
		}
	}
	@Test void npcNameInBodyIsProtectedOnlyByPrefix() {
		var p = ChatClassifier.classify("[NPC] Diana: My Griffin's getting hungry.");
		assertEquals("[NPC] Diana: ", p.prefix());
		assertEquals("My Griffin's getting hungry.", p.body());
	}
}
