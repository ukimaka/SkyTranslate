package ru.skytranslate.core.data;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Надёжное чтение CSV владельца: UTF-8 (BOM/без) или Windows-1251, разделитель , ; или TAB,
 * кавычки RFC 4180, перенос строки внутри ячейки.
 */
public final class CsvReader {
	private CsvReader() {}

	public static final class Table {
		public final String[] header;
		public final List<String[]> rows;
		Table(String[] header, List<String[]> rows) { this.header = header; this.rows = rows; }

		public int col(String... names) {
			if (header == null) return -1;
			for (String name : names) {
				if (name == null) continue;
				for (int i = 0; i < header.length; i++) {
					if (header[i].equalsIgnoreCase(name)) return i;
				}
			}
			return -1;
		}

		public String get(String[] row, int col) {
			if (col < 0 || row == null || col >= row.length) return "";
			String v = row[col];
			if (v == null) return "";
			return v.replace('\u00a0', ' ').trim();
		}
	}

	public static Table read(byte[] bytes) {
		String text = decode(bytes);
		if (text.isEmpty()) return new Table(new String[0], new ArrayList<>());
		// BOM
		if (text.charAt(0) == '\ufeff') text = text.substring(1);
		char delim = detectDelimiter(text);
		List<String[]> all = parse(text, delim);
		// Первая непустая строка — заголовок
		int headerIdx = 0;
		while (headerIdx < all.size() && isEmptyRow(all.get(headerIdx))) headerIdx++;
		if (headerIdx >= all.size()) return new Table(new String[0], new ArrayList<>());
		String[] header = all.get(headerIdx);
		for (int i = 0; i < header.length; i++) header[i] = header[i].replace('\u00a0', ' ').trim();
		List<String[]> rows = new ArrayList<>();
		for (int i = headerIdx + 1; i < all.size(); i++) {
			String[] row = all.get(i);
			if (isEmptyRow(row)) continue;
			rows.add(row);
		}
		return new Table(header, rows);
	}

	private static boolean isEmptyRow(String[] row) {
		for (String c : row) if (c != null && !c.isBlank()) return false;
		return true;
	}

	private static String decode(byte[] bytes) {
		if (bytes == null || bytes.length == 0) return "";
		if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xef && (bytes[1] & 0xff) == 0xbb && (bytes[2] & 0xff) == 0xbf) {
			return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
		}
		try {
			return StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(bytes)).toString();
		} catch (CharacterCodingException e) {
			try {
				return Charset.forName("windows-1251").newDecoder()
						.onMalformedInput(CodingErrorAction.REPLACE)
						.onUnmappableCharacter(CodingErrorAction.REPLACE)
						.decode(ByteBuffer.wrap(bytes)).toString();
			} catch (CharacterCodingException e2) {
				return new String(bytes, StandardCharsets.UTF_8);
			}
		}
	}

	private static char detectDelimiter(String text) {
		int end = text.indexOf('\n');
		if (end < 0) end = text.length();
		String line = text.substring(0, end);
		int comma = 0, semi = 0, tab = 0;
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (c == '"') quoted = !quoted;
			else if (!quoted) {
				if (c == ',') comma++;
				else if (c == ';') semi++;
				else if (c == '\t') tab++;
			}
		}
		if (tab > comma && tab > semi) return '\t';
		if (semi > comma) return ';';
		return ',';
	}

	private static List<String[]> parse(String text, char delim) {
		List<String[]> rows = new ArrayList<>();
		List<String> cells = new ArrayList<>();
		StringBuilder cur = new StringBuilder();
		boolean quoted = false;
		int i = 0, n = text.length();
		while (i < n) {
			char c = text.charAt(i++);
			if (quoted) {
				if (c == '"') {
					if (i < n && text.charAt(i) == '"') { cur.append('"'); i++; }
					else quoted = false;
				} else {
					cur.append(c);
				}
			} else {
				if (c == '"' && cur.length() == 0) {
					quoted = true;
				} else if (c == delim) {
					cells.add(cur.toString());
					cur.setLength(0);
				} else if (c == '\r') {
					// CRLF: обрабатываем на \n; одиночный CR считаем переводом строки
					if (i < n && text.charAt(i) == '\n') { /* ждём \n */ }
					else {
						cells.add(cur.toString()); cur.setLength(0);
						rows.add(cells.toArray(new String[0])); cells.clear();
					}
				} else if (c == '\n') {
					cells.add(cur.toString()); cur.setLength(0);
					rows.add(cells.toArray(new String[0])); cells.clear();
				} else {
					cur.append(c);
				}
			}
		}
		if (cur.length() > 0 || !cells.isEmpty()) {
			cells.add(cur.toString());
			rows.add(cells.toArray(new String[0]));
		}
		return rows;
	}
}
