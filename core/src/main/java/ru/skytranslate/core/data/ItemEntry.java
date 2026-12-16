package ru.skytranslate.core.data;

/** Предмет, NPC, моб или локация из CSV-базы. */
public final class ItemEntry {
	public final String id;
	public final String baseId;
	public final String nameEn;
	public final String ruName;
	public final String kind;
	public final String category;
	public final String itemId;
	public final String file;
	public final String gender; // m/f/n/pl или пусто
	public final String loreEn;
	public final String ruLore;
	public final TranslationStatus nameStatus;
	public final TranslationStatus loreStatus;
	public final String loreFile;

	public ItemEntry(String id, String baseId, String nameEn, String ruName, String kind, String category,
			String itemId, String file, String gender, String loreEn, String ruLore,
			TranslationStatus nameStatus, TranslationStatus loreStatus, String loreFile) {
		this.id = id == null ? "" : id;
		this.baseId = baseId == null ? "" : baseId;
		this.nameEn = nameEn == null ? "" : nameEn;
		this.ruName = ruName == null ? "" : ruName;
		this.kind = kind == null ? "" : kind;
		this.category = category == null ? "" : category;
		this.itemId = itemId == null ? "" : itemId;
		this.file = file == null ? "" : file;
		this.gender = gender == null ? "" : gender;
		this.loreEn = loreEn == null ? "" : loreEn;
		this.ruLore = ruLore == null ? "" : ruLore;
		this.nameStatus = nameStatus;
		this.loreStatus = loreStatus;
		this.loreFile = loreFile == null ? "" : loreFile;
	}

	public boolean hasNameText() { return !ruName.isBlank(); }
	public boolean isNameManual() { return hasNameText() && nameStatus == TranslationStatus.MANUAL; }
	public boolean isNameReview() { return hasNameText() && nameStatus == TranslationStatus.REVIEW; }
	public boolean isNameKeep() { return nameStatus == TranslationStatus.KEEP; }
	public boolean isLoreManual() { return !ruLore.isBlank() && loreStatus == TranslationStatus.MANUAL; }
	public boolean isLoreReview() { return !ruLore.isBlank() && loreStatus == TranslationStatus.REVIEW; }
	public boolean isLoreKeep() { return loreStatus == TranslationStatus.KEEP; }
}
