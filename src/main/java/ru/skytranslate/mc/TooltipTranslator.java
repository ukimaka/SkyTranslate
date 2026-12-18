package ru.skytranslate.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.lore.LorePipeline;
import ru.skytranslate.core.lore.ManualLore;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.service.TranslationService;
import ru.skytranslate.core.text.StyleMarkup;
import ru.skytranslate.core.text.TextNormalizer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Перевод строк item tooltip'а: только имя и lore самого предмета; строки других модов не трогаем.
 *
 * <p>Порядок: (1) ручной слой — статы, заголовки способностей, стоимость/перезарядка, самоцветы,
 * точные lore-строки базы — применяется сразу и не требует нейросети; (2) остальные строки идут
 * в {@link TranslationService} (USER → база → кэш → нейросеть). Ручные строки в LLM не отправляются,
 * а известные термины внутри оставшихся строк предпереводятся в {@link TranslationService}.
 * Ошибка на одной строке не срывает перевод остальных.</p>
 */
public final class TooltipTranslator {
	private static final Pattern STAT_LINE = Pattern.compile("^([^A-Za-z]*)([A-Za-z][A-Za-z /'\\-]{1,42}):\\s*(.*)$");
	/** Только для диагностических тестов: пробрасывать ошибку вместо тихого лога. */
	static volatile boolean rethrowForTests = false;

	private TooltipTranslator() {}

	public static void onTooltip(SkyTranslateClient client, ItemStack stack, List<Component> lines) {
		if (client == null || !client.ready() || stack == null || stack.isEmpty() || lines == null || lines.isEmpty()) return;
		if (!client.active() || client.config() == null || !client.config().enabled) return;
		HoverCapture.update(stack);
		if (AltState.down()) return;
		String namePlain = "";
		Set<String> loreKeys = new HashSet<>();
		String itemId = null;
		try {
			namePlain = TextNormalizer.clean(stack.getHoverName().getString());
			ItemLore lore = stack.get(DataComponents.LORE);
			if (lore != null) {
				List<Component> all = new ArrayList<>(lore.lines());
				all.addAll(lore.styledLines());
				for (Component c : all) {
					String s = TextNormalizer.clean(c.getString());
					String k = TextNormalizer.normalizeKey(s);
					if (!k.isEmpty()) loreKeys.add(k);
				}
			}
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Tooltip metadata extraction failed: {}", t.toString(), t);
		}
		try {
			itemId = itemId(stack);
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Tooltip item id extraction failed: {}", t.toString());
		}
		translateLines(client, namePlain, lines, loreKeys, itemId, onLoadoutScreen());
	}

	private static boolean onLoadoutScreen() {
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.gui != null && mc.gui.screen() != null) {
				return LoadoutTooltip.isLoadoutScreen(mc.gui.screen().getTitle().getString());
			}
		} catch (Throwable ignored) { }
		return false;
	}

	/**
	 * Перевод уже собранного списка строк тултипа (без привязки к ItemStack — используется тестами
	 * и вызывается из {@link #onTooltip} после извлечения имени/lore предмета).
	 *
	 * @param namePlain чистое имя предмета (первая строка тултипа)
	 * @param loreKeys  нормализованные ключи строк оригинального lore; строки вне этого набора не трогаются
	 */
	static void translateLines(SkyTranslateClient client, String namePlain, List<Component> lines, Set<String> loreKeys, String itemId) {
		translateLines(client, namePlain, lines, loreKeys, itemId, false);
	}

	static void translateLines(SkyTranslateClient client, String namePlain, List<Component> lines, Set<String> loreKeys, String itemId, boolean onLoadoutScreen) {
		BaseData base = client.service().base();
		var grp = client.config().groups;
		if (grp == null) return;
		Set<String> keys = loreKeys == null ? new HashSet<>() : loreKeys;
		String nameKey = TextNormalizer.normalizeKey(namePlain == null ? "" : namePlain);
		try {
			// Чистые строки для определения контекста лоудаутов (имена игроков не переводим).
			List<String> plainLines = new ArrayList<>(lines.size());
			for (Component c : lines) plainLines.add(c == null ? "" : TextNormalizer.clean(c.getString()));
			boolean protectLoadoutName = LoadoutTooltip.isLoadoutIcon(namePlain, plainLines, onLoadoutScreen);
			// Позиции soulbound-строк: после них добавим пустую строку перед редкостью.
			List<Integer> soulboundAfter = new ArrayList<>();
			for (int i = 0; i < plainLines.size(); i++) if (LorePipeline.isSoulboundLine(plainLines.get(i))) soulboundAfter.add(i);
			List<Unit> units = new ArrayList<>();
			List<Integer> paraIdx = new ArrayList<>();
			List<String> paraText = new ArrayList<>();
			final TranslationKind[] paraKind = {TranslationKind.LORE_LINE};
			Runnable flush = () -> {
				if (!paraIdx.isEmpty()) {
					units.add(Unit.paragraph(new ArrayList<>(paraIdx), new ArrayList<>(paraText), paraKind[0]));
					paraIdx.clear();
					paraText.clear();
				}
			};
			int nameIdx = -1;
			boolean abilityContext = false;
			Set<Integer> skippedIdx = new HashSet<>();
			Map<Integer, String> originalPlain = new HashMap<>();
			for (int i = 0; i < lines.size(); i++) {
				Component line = lines.get(i);
				if (line == null) { flush.run(); abilityContext = false; continue; }
				String plain = TextNormalizer.clean(line.getString());
				if (plain.isBlank()) { flush.run(); abilityContext = false; continue; }
				originalPlain.put(i, plain);
				String k = TextNormalizer.normalizeKey(plain);
				if (k.isEmpty()) { flush.run(); abilityContext = false; continue; }
				if (k.equals(nameKey) && nameIdx < 0) {
					flush.run();
					abilityContext = false;
					nameIdx = i;
					// Имя лоудаута задаёт игрок — не переводим ни базой, ни кэшем, ни нейросетью.
					if (grp.itemNames && !protectLoadoutName) units.add(Unit.name(i, plain));
					else skippedIdx.add(i);
					continue;
				}
				// Строки, добавленные другими модами (BIN, Champion XP, Museum и т.п.), не входят в оригинальный
				// lore предмета и не переводятся — чтобы не ломать чужие подсказки. Исключение — строки
				// зачарований, которые добавляет SkyHanni (enchant parsing): это игровой текст, его переводим.
				boolean modEnchant = !keys.contains(k) && LorePipeline.isEnchantmentLine(plain);
				if (!keys.contains(k) && !modEnchant) { flush.run(); abilityContext = false; continue; }
				// «Current Name: Hunting» / «Loadout: Hunting»: переводим только подпись, имя игрока оставляем.
				String protectedLine = LoadoutTooltip.protectedLoreLine(plain);
				if (protectedLine != null) {
					flush.run();
					abilityContext = false;
					if (grp.itemLore) {
						if (!applyLine(lines, i, protectedLine, "loadout")) skippedIdx.add(i);
					} else skippedIdx.add(i);
					continue;
				}
				boolean standalone = LorePipeline.isStandalone(plain) || modEnchant;

				// 1. Ручной слой: база + грамматика. Не требует нейросети, в LLM не отправляется.
				ManualLore.Result man = ManualLore.translate(base, plain, abilityContext);
				if (man != null) {
					flush.run();
					boolean enabled;
					String groupLabel;
					switch (man.category()) {
						case STATS, GEMSTONES -> { enabled = grp.itemStats; groupLabel = "stats"; }
						case ABILITY -> { enabled = grp.abilities; groupLabel = "abilities"; }
						case COST -> {
							enabled = abilityContext ? grp.abilities : grp.itemLore;
							groupLabel = abilityContext ? "abilities" : "lore";
						}
						default -> { enabled = grp.itemLore; groupLabel = "lore"; }
					}
					if (!enabled) {
						skippedIdx.add(i);
					} else if (!applyLine(lines, i, man.text(), groupLabel)) {
						skippedIdx.add(i);
					}
					// Контекст блока способности: заголовок/точная способность открывают блок,
					// стоимость и перезарядка его продолжают; статы/самоцветы/описание — закрывают.
					if (man.category() == ManualLore.Category.ABILITY) abilityContext = true;
					else if (man.category() == ManualLore.Category.COST) { /* сохраняем текущий контекст */ }
					else abilityContext = false;
					continue;
				}

				// 2. Не ручное: классифицируем для LLM/кэша.
				if (modEnchant) {
					// Строка зачарований от другого мода (SkyHanni): отдельный короткий перевод.
					flush.run();
					abilityContext = false;
					if (!grp.itemLore) { skippedIdx.add(i); continue; }
					units.add(Unit.single(i, plain, TranslationKind.ENCHANTMENT));
					continue;
				}
				TranslationKind cat = classifyLore(base, plain);
				if (abilityContext && cat == TranslationKind.LORE_LINE) {
					// Продолжение описания способности или её неизвестная строка стоимости/перезарядки —
					// остаётся в блоке «Способности» (группа abilities). Несколько строк-продолжений
					// (например, список бонусов «⁍ …») отправляются одним абзацем, чтобы модель видела
					// контекст всего блока и переводила глаголы в 3-м лице («умножает», а не «умножь»).
					boolean continuation = !standalone || (STAT_LINE.matcher(plain).matches() && plain.indexOf(':') <= 42);
					if (continuation) {
						// Контекст блока способности сохраняем даже при выключенной группе: следующие
						// строки стоимости/перезарядки тоже должны остаться непереведёнными.
						if (!grp.abilities) { flush.run(); skippedIdx.add(i); continue; }
						if (standalone) {
							flush.run();
							units.add(Unit.single(i, plain, TranslationKind.ABILITY));
						} else {
							if (!paraIdx.isEmpty() && paraKind[0] != TranslationKind.ABILITY) flush.run();
							paraKind[0] = TranslationKind.ABILITY;
							paraIdx.add(i);
							paraText.add(plain);
						}
						continue;
					}
				}
				if (cat == TranslationKind.STAT) {
					if (!grp.itemStats) { flush.run(); abilityContext = false; skippedIdx.add(i); continue; }
					flush.run();
					abilityContext = false;
					units.add(Unit.single(i, plain, TranslationKind.STAT));
					continue;
				}
				if (cat == TranslationKind.ABILITY) {
					flush.run();
					abilityContext = true;
					if (!grp.abilities) { skippedIdx.add(i); continue; }
					units.add(Unit.single(i, plain, TranslationKind.ABILITY));
					continue;
				}
				// Описание/прочее.
				TranslationKind lineKind = abilityContext ? TranslationKind.ABILITY : TranslationKind.LORE_LINE;
				if (standalone) {
					flush.run();
					abilityContext = false;
					if (!grp.itemLore) { skippedIdx.add(i); continue; }
					units.add(Unit.single(i, plain, TranslationKind.LORE_LINE));
				} else {
					boolean enabled = lineKind == TranslationKind.ABILITY ? grp.abilities : grp.itemLore;
					if (!enabled) { flush.run(); skippedIdx.add(i); continue; }
					if (!paraIdx.isEmpty() && paraKind[0] != lineKind) flush.run();
					paraKind[0] = lineKind;
					paraIdx.add(i);
					paraText.add(plain);
				}
			}
			flush.run();
			if (units.isEmpty()) { insertSoulboundSpacing(lines, soulboundAfter); return; }

			for (Unit u : units) {
				if (u.kind != TranslationKind.LORE_LINE && u.kind != TranslationKind.ABILITY
						&& u.kind != TranslationKind.ENCHANTMENT) continue;
				List<Component> originals = new ArrayList<>(u.indices.size());
				for (int li : u.indices) originals.add(lines.get(li));
				ComponentTranslator.StyleMarkupData md = ComponentTranslator.encodeMarkup(originals);
				if (md != null) { u.styled = md.markup(); u.styles = md.styles(); u.icons = md.icons(); }
			}
			List<TranslationService.Query> queries = new ArrayList<>();
			for (Unit u : units) queries.add(new TranslationService.Query(u.kind, u.text, itemId, u.styled));
			// Контекст — только имя предмета и строки, которые НЕ уходят на перевод (например, ручные статы).
			Set<Integer> sentIdx = new HashSet<>();
			for (Unit u : units) sentIdx.addAll(u.indices);
			StringBuilder residual = new StringBuilder();
			for (int i = 0; i < lines.size() && residual.length() < 500; i++) {
				if (sentIdx.contains(i) || skippedIdx.contains(i) || lines.get(i) == null) continue;
				String s = TextNormalizer.clean(lines.get(i).getString());
				if (s.isBlank()) continue;
				String orig = originalPlain.get(i);
				// Для описания способности модели нужно видеть и оригинальное английское название:
				// «Способность: Сильное притяжение ПКМ [оригинал: Ability: Big Pull RIGHT CLICK]» —
				// тогда «Pulling a mob…» переводится через «притяжение», а не через стат «Тяга».
				if (orig != null && LorePipeline.isAbilityHeader(orig) && !s.equals(orig)) {
					s = s + " [оригинал: " + orig + "]";
				}
				if (residual.length() > 0) residual.append('\n');
				residual.append(s);
			}
			StringBuilder ctx = new StringBuilder("Hypixel SkyBlock item tooltip: ").append(namePlain == null ? "" : namePlain);
			if (residual.length() > 0) ctx.append("\nДругие строки предмета:\n").append(residual);

			List<TranslationService.Result> results = client.service().translateBatch(queries, ctx.toString(), "tooltip", null);
			if (results == null) return;
			if (results.size() < units.size()) {
				SkyTranslateMod.LOGGER.warn("Tooltip batch returned {} result(s) for {} unit(s); applying available", results.size(), units.size());
			}
			int count = Math.min(units.size(), results.size());
			for (int j = 0; j < count; j++) {
				TranslationService.Result r = results.get(j);
				if (r == null || r.pending() || !r.translated() || r.text() == null || r.text().isBlank()) continue;
				Unit u = units.get(j);
				try {
					String resultText = r.text();
					if (!StyleMarkup.hasMarkup(resultText) && u.icons != null && !u.icons.isEmpty()) {
						resultText = expandIconPlaceholders(resultText, u.icons);
					}
					if (u.styled != null && u.styles != null && StyleMarkup.hasMarkup(resultText)) {
						if (u.indices.size() == 1) {
							int li = u.indices.get(0);
							Component orig = lines.get(li);
							if (orig != null && !r.text().equals(orig.getString())) {
								if (client.config().debug) {
									SkyTranslateMod.LOGGER.info("Tooltip debug: '{}' -> '{}'", TextNormalizer.clean(orig.getString()), r.text());
								}
								lines.set(li, ComponentTranslator.decodeMarkupLine(resultText, u.styles, u.icons, false, null));
							}
						} else {
							applyMarkupParagraph(lines, u, resultText);
						}
					} else if (u.indices.size() == 1) {
						int li = u.indices.get(0);
						Component orig = lines.get(li);
						if (orig == null || resultText.equals(orig.getString())) continue;
						if (client.config().debug) {
							SkyTranslateMod.LOGGER.info("Tooltip debug: '{}' -> '{}'", TextNormalizer.clean(orig.getString()), resultText);
						}
						applyLine(lines, li, resultText, u.kind.id);
					} else {
						applyParagraph(lines, u, resultText);
					}
				} catch (Throwable t) {
					if (rethrowForTests) throw new RuntimeException(t);
					SkyTranslateMod.LOGGER.warn("Tooltip unit rebuild failed: {}", t.toString(), t);
				}
			}
			insertSoulboundSpacing(lines, soulboundAfter);
		} catch (Throwable t) {
			if (rethrowForTests) throw new RuntimeException(t);
			SkyTranslateMod.LOGGER.warn("Tooltip translation failed: {}", t.toString(), t);
		}
	}

	/**
	 * Добавить пустую строку после soulbound-строки (если следующая строка не пустая).
	 * У редкости «ОБЫЧНЫЙ / ЭПИЧЕСКИЙ / ЛЕГЕНДАРНЫЙ» буква «Й» с краткой сверху иначе визуально
	 * касается строки «* Привязано к кооперативу *» / «* Привязан к душе *». Только для предметов
	 * с эффектом привязки; вставка идёт после всех переводов, поэтому индексы unit'ов не ломаются.
	 */
	private static void insertSoulboundSpacing(List<Component> lines, List<Integer> soulboundAfter) {
		if (lines == null || soulboundAfter == null || soulboundAfter.isEmpty()) return;
		for (int k = soulboundAfter.size() - 1; k >= 0; k--) {
			int i = soulboundAfter.get(k);
			if (i < 0 || i >= lines.size() - 1) continue;
			Component next = lines.get(i + 1);
			String nextText = next == null ? "" : TextNormalizer.clean(next.getString());
			if (nextText.isBlank()) continue;
			try {
				lines.add(i + 1, Component.empty());
			} catch (Throwable ignored) {
				// Неизменяемый список (нестандартный рендерер) — просто пропускаем отступ.
			}
		}
	}

	private static String expandIconPlaceholders(String text, Map<String, String> icons) {
		if (text == null || icons == null || icons.isEmpty() || text.indexOf("⟦i") < 0) return text;
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("⟦i(\\d+)⟧").matcher(text);
		StringBuilder out = new StringBuilder();
		int last = 0;
		while (m.find()) {
			String glyph = icons.get("i" + m.group(1));
			if (glyph == null) continue;
			out.append(text, last, m.start()).append(glyph);
			last = m.end();
		}
		out.append(text, last, text.length());
		return out.toString();
	}

	private static void applyMarkupParagraph(List<Component> lines, Unit u, String marked) {
		try {
			List<Component> originals = new ArrayList<>(u.indices.size());
			for (int li : u.indices) originals.add(lines.get(li));
			List<Component> rebuilt = ComponentTranslator.decodeMarkupParagraph(marked, u.styles, u.icons, originals, false, null);
			for (int q = 0; q < u.indices.size() && q < rebuilt.size(); q++) {
				Component c = rebuilt.get(q);
				if (c != null) lines.set(u.indices.get(q), c);
			}
		} catch (Throwable t) {
			if (rethrowForTests) throw new RuntimeException(t);
			SkyTranslateMod.LOGGER.warn("Tooltip markup rebuild failed: {}", t.toString(), t);
		}
	}

	/** Пересобрать абзац целиком: цвета/иконки считаются по всему абзацу, затем текст режется на строки. */
	private static void applyParagraph(List<Component> lines, Unit u, String translated) {
		if (translated == null || translated.isBlank()) return;
		try {
			List<Component> originals = new ArrayList<>(u.indices.size());
			for (int li : u.indices) originals.add(lines.get(li));
			List<Component> rebuilt = ComponentTranslator.rebuildParagraph(originals, translated, false, null);
			int n = Math.min(u.indices.size(), rebuilt == null ? 0 : rebuilt.size());
			for (int q = 0; q < n; q++) {
				Component c = rebuilt.get(q);
				if (c != null) lines.set(u.indices.get(q), c);
			}
		} catch (Throwable t) {
			if (rethrowForTests) throw new RuntimeException(t);
			SkyTranslateMod.LOGGER.warn("Tooltip paragraph rebuild failed: {}", t.toString(), t);
		}
	}

	/** Безопасно пересобрать одну строку: ошибка форматирования не должна срывать остальные строки. */
	private static boolean applyLine(List<Component> lines, int idx, String translated, String label) {
		try {
			if (translated == null || translated.isBlank()) return false;
			Component orig = lines.get(idx);
			if (orig == null || translated.equals(orig.getString())) return false;
			Component rebuilt;
			try {
				rebuilt = ComponentTranslator.rebuild(orig, translated, false, null);
			} catch (Throwable styleError) {
				if (rethrowForTests) throw styleError;
				// Ошибка сопоставления стилей не должна оставлять строку английской: показываем перевод
				// с базовым стилем оригинала (цвет/курсив), пусть и без идеальной раскраски.
				SkyTranslateMod.LOGGER.warn("Tooltip style rebuild failed ({}), using base style: {}", label, styleError.toString());
				rebuilt = Component.literal(translated).withStyle(orig.getStyle());
			}
			if (rebuilt == null) return false;
			lines.set(idx, rebuilt);
			return true;
		} catch (Throwable t) {
			if (rethrowForTests) throw new RuntimeException(t);
			SkyTranslateMod.LOGGER.warn("Tooltip line rebuild failed ({}): {}", label, t.toString(), t);
			return false;
		}
	}

	private static final class Unit {
		final TranslationKind kind;
		final List<Integer> indices;
		final List<String> originals;
		final String text;
		String styled;
		Map<String, Style> styles;
		Map<String, String> icons;

		private Unit(TranslationKind kind, List<Integer> indices, List<String> originals, String text) {
			this.kind = kind;
			this.indices = indices;
			this.originals = originals;
			this.text = text;
		}

		static Unit name(int index, String text) {
			return new Unit(TranslationKind.ITEM_NAME, List.of(index), List.of(text), text);
		}

		static Unit single(int index, String text, TranslationKind kind) {
			return new Unit(kind, List.of(index), List.of(text), text);
		}

		static Unit paragraph(List<Integer> indices, List<String> originals, TranslationKind kind) {
			return new Unit(kind, indices, originals, LorePipeline.joinParagraph(originals));
		}
	}

	/**
	 * Категория не-ручной строки: стат (если вдруг не поймал ручной слой), заголовок способности,
	 * точная способность из базы или обычное описание.
	 */
	private static TranslationKind classifyLore(BaseData base, String plain) {
		try {
			Matcher m = STAT_LINE.matcher(plain);
			if (m.matches() && base.lookupStat(m.group(2).trim()) != null) return TranslationKind.STAT;
			if (LorePipeline.isAbilityHeader(plain)) return TranslationKind.ABILITY;
			if (LorePipeline.isStandalone(plain) && base.lookupAbility(plain) != null) return TranslationKind.ABILITY;
		} catch (Throwable ignored) { }
		return TranslationKind.LORE_LINE;
	}

	private static String itemId(ItemStack stack) {
		try {
			CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
			if (cd == null) return null;
			CompoundTag tag = cd.copyTag();
			if (tag.contains("id")) {
				var s = tag.getString("id");
				if (s.isPresent() && !s.get().isBlank()) return s.get();
			}
			if (tag.contains("ExtraAttributes")) {
				var ea = tag.getCompound("ExtraAttributes");
				if (ea.isPresent() && ea.get().contains("id")) {
					var s = ea.get().getString("id");
					if (s.isPresent() && !s.get().isBlank()) return s.get();
				}
			}
		} catch (Throwable ignored) { }
		return null;
	}
}
