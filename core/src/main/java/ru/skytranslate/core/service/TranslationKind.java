package ru.skytranslate.core.service;

/** Виды строк, для которых работает перевод и кэш. */
public enum TranslationKind {
	ITEM_NAME("item_name"),
	ITEM_LORE("item_lore"),
	LORE_LINE("lore_line"),
	ABILITY("ability"),
	STAT("stat"),
	ENCHANTMENT("enchantment"),
	REFORGE("reforge"),
	RARITY("rarity"),
	UI("ui"),
	MENU_TITLE("menu_title"),
	SIDEBAR("sidebar"),
	TAB("tab"),
	ACTION_BAR("action_bar"),
	TITLE("title"),
	BOSS_BAR("boss_bar"),
	NPC_NAME("npc_name"),
	MOB_NAME("mob_name"),
	LOCATION("location"),
	SIGN("sign"),
	CHAT_NPC("chat_npc"),
	CHAT_SYSTEM("chat_system"),
	QUEST("quest"),
	PLAYER_CHAT("player_chat");

	public final String id;
	TranslationKind(String id) { this.id = id; }

	public static TranslationKind fromId(String id) {
		if (id == null) return null;
		for (TranslationKind k : values()) if (k.id.equalsIgnoreCase(id) || k.name().equalsIgnoreCase(id)) return k;
		return null;
	}
}
