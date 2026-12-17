package ru.skytranslate.mc;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import ru.skytranslate.SkyTranslateMod;
import ru.skytranslate.core.data.BaseData;
import ru.skytranslate.core.lore.LorePipeline;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.service.TranslationService;
import ru.skytranslate.core.text.TextNormalizer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Перевод строк item tooltip'а: только имя и lore самого предмета; строки других модов не трогаем.
 * Lore-конвейер: абзацы (несколько строк описания) переводятся одним запросом с контекстом,
 * результат раскладывается обратно по строкам с сохранением стилей; статы/заголовки/списки — отдельно.
 */
public final class TooltipTranslator {
	private static final Pattern STAT_LINE = Pattern.compile("^([^A-Za-z]*)([A-Za-z][A-Za-z /'\\-]{1,42}):\\s*(.*)$");

	private TooltipTranslator() {}

	public static void onTooltip(SkyTranslateClient client, ItemStack stack, List<Component> lines) {
		if (client == null || !client.ready() || stack == null || stack.isEmpty() || lines == null || lines.isEmpty()) return;
		if (!client.active() || client.config() == null || !client.config().enabled) return;
		HoverCapture.update(stack);
		if (AltState.down()) return;
		var grp = client.config().groups;
		if (grp == null) return;
		try {
			BaseData base = client.service().base();
			String namePlain = TextNormalizer.clean(stack.getHoverName().getString());
			String nameKey = TextNormalizer.normalizeKey(namePlain);
			Set<String> loreKeys = new HashSet<>();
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
			String itemId = itemId(stack);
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
			java.util.Set<Integer> skippedIdx = new HashSet<>();
			for (int i = 0; i < lines.size(); i++) {
				Component line = lines.get(i);
				if (line == null) { flush.run(); abilityContext = false; continue; }
				String plain = TextNormalizer.clean(line.getString());
				if (plain.isBlank()) { flush.run(); abilityContext = false; continue; }
				String k = TextNormalizer.normalizeKey(plain);
				if (k.isEmpty()) { flush.run(); abilityContext = false; continue; }
				if (k.equals(nameKey) && nameIdx < 0) {
					flush.run();
					abilityContext = false;
					nameIdx = i;
					if (grp.itemNames) units.add(Unit.name(i, plain));
					else skippedIdx.add(i);
					continue;
				}
				if (!loreKeys.contains(k)) { flush.run(); abilityContext = false; continue; }
				boolean standalone = LorePipeline.isStandalone(plain);
				TranslationKind cat = classifyLore(base, plain);
				if (cat == TranslationKind.STAT) {
					// Ручные статы из базы: не отправляем в LLM, собираем сразу.
					String composed = tryBaseStatLine(base, plain);
					if (composed != null) {
						flush.run();
						abilityContext = false;
						if (grp.itemStats) lines.set(i, ComponentTranslator.rebuild(line, composed, false, null));
						else skippedIdx.add(i);
						continue;
					}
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
				// Описание/способности: выключенная группа оставляет строки оригинальными,
				// включая ручные переводы базы. Строки-продолжения после заголовка способности
				// относятся к блоку способности (например, её описание и стоимость).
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
			if (units.isEmpty()) return;

			List<TranslationService.Query> queries = new ArrayList<>();
			for (Unit u : units) {
				queries.add(new TranslationService.Query(u.kind, u.text, itemId));
			}
			// Контекст — только имя предмета и строки, которые НЕ уходят на перевод (например, статы из базы).
			// Раньше сюда дублировался весь lore (до 1400 символов), хотя те же строки уже лежат в items запроса.
			Set<Integer> sentIdx = new HashSet<>();
			for (Unit u : units) sentIdx.addAll(u.indices);
			StringBuilder residual = new StringBuilder();
			for (int i = 0; i < lines.size() && residual.length() < 500; i++) {
				if (sentIdx.contains(i) || skippedIdx.contains(i) || lines.get(i) == null) continue;
				String s = TextNormalizer.clean(lines.get(i).getString());
				if (s.isBlank()) continue;
				if (residual.length() > 0) residual.append('\n');
				residual.append(s);
			}
			StringBuilder ctx = new StringBuilder("Hypixel SkyBlock item tooltip: ").append(namePlain);
			if (residual.length() > 0) ctx.append("\nДругие строки предмета:\n").append(residual);
			List<TranslationService.Result> results = client.service().translateBatch(queries, ctx.toString(), "tooltip", null);
			for (int j = 0; j < units.size(); j++) {
				TranslationService.Result r = results.get(j);
				if (r == null || r.pending() || !r.translated() || r.text() == null || r.text().isBlank()) continue;
				Unit u = units.get(j);
				if (u.indices.size() == 1) {
					int li = u.indices.get(0);
					Component orig = lines.get(li);
					if (orig == null || r.text().equals(orig.getString())) continue;
					Component rebuilt = ComponentTranslator.rebuild(orig, r.text(), false, null);
					if (client.config().debug) SkyTranslateMod.LOGGER.info("Tooltip debug: '{}' -> '{}'\n  before={}\n  after={}", TextNormalizer.clean(orig.getString()), r.text(), ComponentTranslator.describe(orig), ComponentTranslator.describe(rebuilt));
					lines.set(li, rebuilt);
				} else {
					List<String> parts = LorePipeline.splitProportional(r.text(), u.originals);
					for (int q = 0; q < u.indices.size() && q < parts.size(); q++) {
						String part = parts.get(q);
						if (part == null || part.isBlank()) continue;
						int li = u.indices.get(q);
						Component orig = lines.get(li);
						if (orig == null || part.equals(orig.getString())) continue;
						Component rebuilt = ComponentTranslator.rebuild(orig, part, false, null);
					if (client.config().debug) SkyTranslateMod.LOGGER.info("Tooltip para debug: '{}' -> '{}'\n  before={}\n  after={}", TextNormalizer.clean(orig.getString()), part, ComponentTranslator.describe(orig), ComponentTranslator.describe(rebuilt));
					lines.set(li, rebuilt);
					}
				}
			}
		} catch (Throwable t) {
			SkyTranslateMod.LOGGER.warn("Tooltip translation failed: {}", t.toString());
		}
	}

	private static final class Unit {
		final TranslationKind kind;
		final List<Integer> indices;
		final List<String> originals;
		final String text;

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
	 * Категория строки описания для групп «Характеристики / Описание / Способности».
	 * Характеристика — короткая строка «Стат: значение», где метка есть в таблице статов базы.
	 * Способность — заголовок способности/бонуса или строка, найденная в таблице способностей.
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

	/** "Health: +120" -> "Здоровье: +120" по ручной таблице статов. Возвращает null, если это не стат. */
	private static String tryBaseStatLine(BaseData base, String plain) {
		Matcher m = STAT_LINE.matcher(plain);
		if (!m.matches()) return null;
		String prefix = m.group(1) == null ? "" : m.group(1);
		String label = m.group(2).trim();
		String ru = base.lookupStat(label);
		if (ru == null || ru.isBlank()) return null;
		String val = m.group(3).trim();
		return prefix + ru + (val.isEmpty() ? ":" : ": " + val);
	}
}
