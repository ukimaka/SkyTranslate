package ru.skytranslate.mc;

import net.minecraft.network.chat.Component;
import ru.skytranslate.core.service.TranslationKind;
import ru.skytranslate.core.service.TranslationService;

import java.util.ArrayList;
import java.util.List;

/**
 * Перевод заголовка/подвала Tab-листа построчно.
 *
 * <p>Подвал Hypixel — это многоколоночная таблица: строки выровнены пробелами (в том числе
 * ведущими), а третья колонка (Forges / Active Effects / Cookie Buff) держится на отступах.
 * Раньше весь подвал уходил в модель одной строкой, и модель переформатировала/съедала отступы,
 * из-за чего третья колонка «ехала». Здесь каждая строка переводится отдельно, а её ведущие
 * и хвостовые пробелы, пустые строки и количество строк сохраняются из оригинала.</p>
 */
public final class TabTranslator {
	private TabTranslator() {}

	public static Component translate(SkyTranslateClient client, Component original) {
		if (original == null || client == null) return original;
		try {
			String plain = original.getString();
			if (plain == null || plain.isBlank()) return original;
			String[] rawLines = plain.split("\n", -1);
			List<Line> lines = new ArrayList<>(rawLines.length);
			List<TranslationService.Query> queries = new ArrayList<>();
			for (String raw : rawLines) {
				int a = 0, b = raw.length();
				while (a < b && Character.isWhitespace(raw.charAt(a))) a++;
				while (b > a && Character.isWhitespace(raw.charAt(b - 1))) b--;
				String prefix = raw.substring(0, a);
				String core = raw.substring(a, b);
				String suffix = raw.substring(b);
				Line ln = new Line(raw, prefix, core, suffix);
				lines.add(ln);
				if (!core.isEmpty()) {
					TranslationKind kind = TranslationKind.TAB;
					try {
						if (client.service() != null && client.service().base() != null && client.service().base().isLocationLine(core)) {
							kind = TranslationKind.LOCATION;
						}
					} catch (Throwable ignored) { }
					queries.add(new TranslationService.Query(kind, core));
				}
			}
			if (queries.isEmpty()) return original;
			List<TranslationService.Result> results = client.service().translateBatch(queries, "Hypixel SkyBlock tab list", "tab", null);
			StringBuilder out = new StringBuilder(plain.length() + 32);
			int qi = 0;
			boolean any = false;
			for (Line ln : lines) {
				if (out.length() > 0) out.append('\n');
				if (ln.core.isEmpty()) {
					out.append(ln.raw);
					continue;
				}
				TranslationService.Result r = qi < results.size() ? results.get(qi) : null;
				qi++;
				if (r != null && !r.pending() && r.translated() && r.text() != null && !r.text().isBlank()) {
					String tr = r.text().strip();
					if (!tr.isEmpty() && !tr.equals(ln.core)) {
						out.append(ln.prefix).append(tr).append(ln.suffix);
						any = true;
						continue;
					}
				}
				out.append(ln.raw);
			}
			String joined = out.toString();
			if (!any || joined.equals(plain)) return original;
			return ComponentTranslator.rebuild(original, joined, false, null);
		} catch (Throwable t) {
			return original;
		}
	}

	private record Line(String raw, String prefix, String core, String suffix) { }
}
