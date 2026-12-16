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
	@Test void npcNameInBodyIsProtectedOnlyByPrefix() {
		var p = ChatClassifier.classify("[NPC] Diana: My Griffin's getting hungry.");
		assertEquals("[NPC] Diana: ", p.prefix());
		assertEquals("My Griffin's getting hungry.", p.body());
	}
}
