package ru.skytranslate.core.update;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Сравнение версий вида 0.1.0-alpha.8 / v0.1.0-alpha.10 / 1.2.3. */
public final class VersionCompare {
	private VersionCompare() {}

	/** > 0, если a новее b; 0 — равны; < 0 — a старее b. */
	public static int compare(String a, String b) {
		String va = clean(a);
		String vb = clean(b);
		String[] pa = splitPre(va);
		String[] pb = splitPre(vb);
		int core = compareParts(splitCore(pa[0]), splitCore(pb[0]), true);
		if (core != 0) return core;
		String preA = pa[1];
		String preB = pb[1];
		if (preA.isEmpty() && preB.isEmpty()) return 0;
		if (preA.isEmpty()) return 1;  // релиз новее предрелиза
		if (preB.isEmpty()) return -1;
		return comparePre(preA, preB);
	}

	public static boolean isNewer(String remote, String local) {
		return compare(remote, local) > 0;
	}

	/** Убирает ведущую v и пробелы, отбрасывает метаданные сборки (+...). */
	public static String clean(String v) {
		if (v == null) return "";
		String s = v.trim();
		while (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
		int plus = s.indexOf('+');
		if (plus >= 0) s = s.substring(0, plus);
		return s.trim();
	}

	private static String[] splitPre(String v) {
		int dash = v.indexOf('-');
		if (dash < 0) return new String[]{v, ""};
		return new String[]{v.substring(0, dash), v.substring(dash + 1)};
	}

	private static List<String> splitCore(String core) {
		List<String> out = new ArrayList<>();
		for (String p : core.split("[._]")) {
			if (!p.isEmpty()) out.add(p);
		}
		return out;
	}

	private static int compareParts(List<String> a, List<String> b, boolean core) {
		int n = Math.max(a.size(), b.size());
		for (int i = 0; i < n; i++) {
			String x = i < a.size() ? a.get(i) : "0";
			String y = i < b.size() ? b.get(i) : "0";
			int c = compareToken(x, y);
			if (c != 0) return c;
		}
		return 0;
	}

	private static int comparePre(String a, String b) {
		String[] xa = a.toLowerCase(Locale.ROOT).split("[.-]");
		String[] xb = b.toLowerCase(Locale.ROOT).split("[.-]");
		int n = Math.max(xa.length, xb.length);
		for (int i = 0; i < n; i++) {
			String x = i < xa.length ? xa[i] : "";
			String y = i < xb.length ? xb[i] : "";
			int c = comparePreToken(x, y);
			if (c != 0) return c;
		}
		return 0;
	}

	private static int comparePreToken(String x, String y) {
		if (x.equals(y)) return 0;
		if (x.isEmpty()) return -1;
		if (y.isEmpty()) return 1;
		boolean nx = x.chars().allMatch(Character::isDigit);
		boolean ny = y.chars().allMatch(Character::isDigit);
		if (nx && ny) {
			try { return Long.compare(Long.parseLong(x), Long.parseLong(y)); } catch (Exception ignored) { }
		}
		int rx = preRank(x), ry = preRank(y);
		if (rx != ry) return Integer.compare(rx, ry);
		// неизвестные слова: числовой токен считается новее буквенного, иначе лексикографически
		return x.compareTo(y);
	}

	private static int preRank(String s) {
		String t = s.replaceAll("[^a-z]", "");
		if (t.startsWith("alpha") || t.equals("a")) return 1;
		if (t.startsWith("beta") || t.equals("b")) return 2;
		if (t.equals("rc") || t.startsWith("pre")) return 3;
		return 4;
	}

	private static int compareToken(String x, String y) {
		boolean nx = x.chars().allMatch(Character::isDigit);
		boolean ny = y.chars().allMatch(Character::isDigit);
		if (nx && ny) {
			try { return Long.compare(Long.parseLong(x), Long.parseLong(y)); } catch (Exception ignored) { }
		}
		if (nx != ny) return nx ? 1 : -1;
		return x.compareToIgnoreCase(y);
	}
}
