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
		if (!client.active() || !client.config().surfaces.tooltips) return;
		HoverCapture.update(stack);
		if (client.config().showOriginalOnAlt && AltState.down()) return;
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
			Runnable flush = () -> {
				if (!paraIdx.isEmpty()) {
					units.add(Unit.paragraph(new ArrayList<>(paraIdx), new ArrayList<>(paraText)));
					paraIdx.clear();
					paraText.clear();
				}
			};
			int nameIdx = -1;
			for (int i = 0; i < lines.size(); i++) {
				Component line = lines.get(i);
				if (line == null) { flush.run(); continue; }
				String plain = TextNormalizer.clean(line.getString());
				if (plain.isBlank()) { flush.run(); continue; }
				String k = TextNormalizer.normalizeKey(plain);
				if (k.isEmpty()) { flush.run(); continue; }
				if (k.equals(nameKey) && nameIdx < 0) {
					flush.run();
					nameIdx = i;
					units.add(Unit.name(i, plain));
					continue;
				}
				if (!loreKeys.contains(k)) { flush.run(); continue; }
				// Ручные статы из базы: не отправляем в LLM, собираем сразу.
				String composed = tryBaseStatLine(base, plain);
				if (composed != null) {
					flush.run();
					lines.set(i, ComponentTranslator.rebuild(line, composed, false, null));
					continue;
				}
				// Абзац описания — группируем; статы/заголовки/зачарования/редкости — по отдельности.
				if (LorePipeline.isStandalone(plain)) {
					flush.run();
					units.add(Unit.single(i, plain));
				} else {
					paraIdx.add(i);
					paraText.add(plain);
				}
			}
			flush.run();
			if (units.isEmpty()) return;

			List<TranslationService.Query> queries = new ArrayList<>();
			for (Unit u : units) {
				queries.add(new TranslationService.Query(u.name ? TranslationKind.ITEM_NAME : TranslationKind.LORE_LINE, u.text, itemId));
			}
			// Контекст — только имя предмета и строки, которые НЕ уходят на перевод (например, статы из базы).
			// Раньше сюда дублировался весь lore (до 1400 символов), хотя те же строки уже лежат в items запроса.
			Set<Integer> sentIdx = new HashSet<>();
			for (Unit u : units) sentIdx.addAll(u.indices);
			StringBuilder residual = new StringBuilder();
			for (int i = 0; i < lines.size() && residual.length() < 500; i++) {
				if (sentIdx.contains(i) || lines.get(i) == null) continue;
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
		final boolean name;
		final List<Integer> indices;
		final List<String> originals;
		final String text;

		private Unit(boolean name, List<Integer> indices, List<String> originals, String text) {
			this.name = name;
			this.indices = indices;
			this.originals = originals;
			this.text = text;
		}

		static Unit name(int index, String text) {
			return new Unit(true, List.of(index), List.of(text), text);
		}

		static Unit single(int index, String text) {
			return new Unit(false, List.of(index), List.of(text), text);
		}

		static Unit paragraph(List<Integer> indices, List<String> originals) {
			return new Unit(false, indices, originals, LorePipeline.joinParagraph(originals));
		}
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
