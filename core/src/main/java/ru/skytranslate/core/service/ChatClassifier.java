package ru.skytranslate.core.service;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Дешёвый классификатор чата Hypixel по чистому тексту (без стилей). */
public final class ChatClassifier {
	public enum ChatKind { NPC, QUEST, SYSTEM, PLAYER }

	/** prefix остаётся как в оригинале, body переводится. */
	public record Parts(ChatKind kind, String prefix, String body, String npcName, String channel) {
		public boolean translatePlayerBody() { return kind == ChatKind.PLAYER; }
	}

	private static final Pattern NPC = Pattern.compile("^\\[(NPC|BOSS)]\\s+([^:]{1,64}):\\s?(.*)$");
	private static final Pattern OBJECTIVE = Pattern.compile("^(?:New\\s+)?Objective:\\s*(.*)$", Pattern.CASE_INSENSITIVE);
	private static final Pattern CHANNEL = Pattern.compile("^(Guild|Party|Co-op|Coop|Officer|All|From|To|Friend|Friends|Msg|Whisper|Reply|PM|DMs?)\\s*>\\s*(.*)$", Pattern.CASE_INSENSITIVE);
	/** Hypixel: [уровень] [символ] [ранг] Ник: сообщение; ранг/символ могут отсутствовать. */
	private static final Pattern RANKED = Pattern.compile("^(?:\\[\\d{1,4}\\]\\s*)?(?:[^\\x00-\\x7F]+\\s*)?\\[([^\\]]{1,28})\\]\\s+(?:[^\\x00-\\x7F]+\\s*)?([A-Za-z0-9_]{2,16}):\\s?(.*)$");
	/** [286] Ник: сообщение — без ранга/символа. */
	private static final Pattern LEVEL_NAME = Pattern.compile("^(?:\\[\\d{1,4}\\]\\s*)(?:[^\\x00-\\x7F]+\\s*)?([A-Za-z0-9_]{2,16}):\\s?(.*)$");
	/** Личные сообщения: From/To [ранг] Ник: текст. */
	private static final Pattern PRIVATE_MSG = Pattern.compile("^(From|To|Msg|Whisper|PM|DM)\\s+(?:\\[[^\\]]{1,28}\\]\\s+)?([A-Za-z0-9_]{2,16}):\\s?(.*)$");
	private static final Pattern SIMPLE_NAME = Pattern.compile("^([A-Za-z0-9_]{2,16}):\\s?(.*)$");
	/** Анонсы входа игроков в лобби: не переводим и не тратим на них LLM-токены. */
	private static final Pattern LOBBY_JOIN = Pattern.compile("(?i)(?:^|[\\s>])(?:slid into|joined|entered) the lobby!\\s*[<\\s]*$");

	/** Префиксы системных сообщений Hypixel, которые не являются игроками. */
	private static final String[] SYSTEM_PREFIXES = {
			"NPC", "BOSS", "SKYBLOCK", "SKYBLOCK!", "BAZAAR", "AUCTION", "AUCTION HOUSE", "AH", "SBN", "COOP", "CO-OP",
			"PARTY", "GUILD", "OFFICER", "FRIEND", "FRIENDS", "MSG", "FROM", "TO", "REPLY", "WHISPER", "PM", "DM",
			"DMs", "WARP", "INFO", "TIP", "SERVER", "HYPIXEL", "QUEST", "SLAYER", "EVENT", "MAYOR", "MINISTER",
			"CHAT", "CO-OP", "COOP", "ACHIEVEMENT", "CHALLENGE", "COLLECTION", "SKILL", "RNG", "PET", "DUNGEON",
			"CATACOMBS", "MUSEUM", "GARDEN", "MINING", "FISHING", "FARMING", "FORAGING", "BAZAAR", "TRADE", "TRADING"
	};

	private ChatClassifier() {}

	/**
	 * Анонс подключения игрока к лобби ("[MVP+] Name slid into the lobby!", "[MVP+] Name joined the lobby!").
	 * Такие строки не переводим: это служебный шум лобби, а не игровой текст.
	 */
	public static boolean isLobbyJoin(String raw) {
		if (raw == null) return false;
		String s = raw.replaceAll("\u00a7.", " ").trim();
		if (s.isEmpty() || s.contains(": ")) return false; // не трогаем чат игроков/NPC с двоеточием
		return LOBBY_JOIN.matcher(s).find();
	}

	public static Parts classify(String raw) {
		if (raw == null) return new Parts(ChatKind.SYSTEM, "", "", "", "");
		String s = raw;
		Matcher m = NPC.matcher(s);
		if (m.matches()) {
			String head = s.substring(0, s.length() - m.group(3).length());
			return new Parts(ChatKind.NPC, head, m.group(3), m.group(2).trim(), "NPC");
		}
		m = OBJECTIVE.matcher(s);
		if (m.matches()) return new Parts(ChatKind.QUEST, "", s, "", "QUEST");

		m = CHANNEL.matcher(s);
		if (m.matches()) {
			String channel = m.group(1);
			String rest = m.group(2);
			// "Guild > [rank] Name: message" — сохраняем всё до ": " включительно.
			int idx = rest.indexOf(": ");
			if (idx < 0) idx = rest.indexOf(':');
			if (idx >= 0) {
				String prefix = s.substring(0, s.length() - (rest.length() - idx)) + ":";
				if (idx + 1 < rest.length() && rest.charAt(idx + 1) == ' ') prefix += " ";
				String body = rest.substring(Math.min(rest.length(), idx + (prefix.endsWith(" ") ? 2 : 1)));
				return new Parts(ChatKind.PLAYER, prefix, body, "", channel);
			}
			return new Parts(ChatKind.PLAYER, s.substring(0, s.length() - rest.length()), rest, "", channel);
		}
		m = RANKED.matcher(s);
		if (m.matches() && !isSystemPrefix(m.group(1))) {
			String prefix = s.substring(0, s.length() - m.group(3).length());
			return new Parts(ChatKind.PLAYER, prefix, m.group(3), "", "RANKED");
		}
		m = LEVEL_NAME.matcher(s);
		if (m.matches() && !isSystemPrefix(m.group(1))) {
			String prefix = s.substring(0, s.length() - m.group(2).length());
			return new Parts(ChatKind.PLAYER, prefix, m.group(2), "", "LEVEL_NAME");
		}
		m = PRIVATE_MSG.matcher(s);
		if (m.matches()) {
			String prefix = s.substring(0, s.length() - m.group(3).length());
			return new Parts(ChatKind.PLAYER, prefix, m.group(3), "", "PRIVATE");
		}
		// Гильдия/пати без ">": "[Guild] Name: ..." и т.п. — не трогаем системные [SkyBlock].
		m = SIMPLE_NAME.matcher(s);
		if (m.matches()) {
			String name = m.group(1);
			if (!name.equalsIgnoreCase("Note") && !name.equalsIgnoreCase("Tip") && !name.equalsIgnoreCase("Objective")
					&& !name.equalsIgnoreCase("Info") && !name.equalsIgnoreCase("Warning")) {
				return new Parts(ChatKind.PLAYER, name + ": ", m.group(2), "", "NAME");
			}
		}
		return new Parts(ChatKind.SYSTEM, "", s, "", "SYSTEM");
	}

	private static boolean isSystemPrefix(String prefix) {
		String p = prefix.trim().toUpperCase(Locale.ROOT);
		if (p.startsWith("MVP") || p.startsWith("VIP") || p.equals("GM") || p.equals("MOD") || p.equals("ADMIN")
				|| p.equals("HELPER") || p.equals("OWNER") || p.equals("YOUTUBE") || p.equals("YT") || p.startsWith("BUILD TEAM")
				|| p.startsWith("MAYOR") || p.startsWith("MINISTER")) return false;
		for (String sp : SYSTEM_PREFIXES) if (p.equals(sp) || p.startsWith(sp + " ")) return true;
		return false;
	}
}
