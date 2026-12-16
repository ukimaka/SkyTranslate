#!/usr/bin/env python3
"""Render a CSV review sheet as a dark, editable HTML page.

Usage:
    python3 tools/render_review.py data/ability_names_draft.csv data/ability_names_draft.html \
        --title "SkyTranslate — калибровка способностей" \
        --subtitle "43 черновика с контекстом из Hypixel SkyBlock Wiki"

The page is editable in the browser. If it is opened from
`tools/review_server.py`, the "Сохранить" button writes directly to the CSV.
If it is opened as a plain file, the same button downloads an updated CSV.
"""

from __future__ import annotations

import argparse
import csv
import html
import json
import os
from collections import Counter
from datetime import datetime, timezone


FLAG_CLASS = {
    "OUTDATED": "red",
    "NAME_MISMATCH": "amber",
    "FRAGMENT": "gray",
    "CONTROL_HINT": "cyan",
    "MEME": "purple",
    "TODO": "amber",
    "REVIEW": "cyan",
    "TRANSLATED": "green",
    "APPROVED": "green",
    "KEEP": "gray",
    "DRAFT": "blue",
    "FIX": "amber",
    "REJECT": "red",
}

STATUS_CLASS = {
    "APPROVED": "green",
    "TRANSLATED": "green",
    "DRAFT": "blue",
    "TODO": "amber",
    "REVIEW": "cyan",
    "FIX": "amber",
    "REJECT": "red",
    "KEEP": "gray",
    "PROPOSED": "blue",
    "DISPUTED": "amber",
}

STATUS_OPTIONS = [
    "DRAFT",
    "APPROVED",
    "FIX",
    "REJECT",
    "PROPOSED",
    "DISPUTED",
    "REVIEW",
    "TODO",
    "KEEP",
    "TRANSLATED",
]

CSS = r"""
:root {
  color-scheme: dark;
  --bg: #0b0e14;
  --bg-glow: #172033;
  --panel: #121722;
  --panel-2: #18202d;
  --panel-3: #1e2838;
  --border: #2a3444;
  --border-soft: #212a38;
  --text: #e6edf3;
  --text-soft: #c7d0db;
  --muted: #8b98a9;
  --accent: #6cb6ff;
  --green: #7ee787;
  --amber: #e3b341;
  --red: #ff7b72;
  --purple: #d2a8ff;
  --cyan: #76e3ea;
  --blue: #79c0ff;
}
* { box-sizing: border-box; }
html { background: var(--bg); }
body {
  margin: 0;
  padding: 34px 28px 56px;
  min-height: 100vh;
  background:
    radial-gradient(900px 480px at 8% -8%, var(--bg-glow) 0%, transparent 60%),
    radial-gradient(700px 420px at 100% 0%, #1b1730 0%, transparent 55%),
    var(--bg);
  color: var(--text);
  font-family: ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif;
  font-size: 15px;
  line-height: 1.45;
}
.wrap { max-width: 1680px; margin: 0 auto; }
.eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
  color: var(--accent);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .14em;
  text-transform: uppercase;
}
.eyebrow::before {
  content: "";
  width: 7px; height: 7px; border-radius: 50%;
  background: var(--green);
  box-shadow: 0 0 12px var(--green);
}
h1 {
  margin: 0 0 8px;
  font-size: clamp(24px, 3vw, 34px);
  line-height: 1.15;
  letter-spacing: -0.02em;
}
.sub {
  max-width: 980px;
  margin: 0 0 22px;
  color: var(--muted);
  font-size: 14px;
}
.sub code {
  padding: 2px 6px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: #0f141d;
  color: var(--text-soft);
  font-size: 12px;
}
.summary {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0 0 18px;
}
.badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border: 1px solid var(--border);
  border-radius: 999px;
  background: #0f141d;
  color: var(--text-soft);
  font-size: 12px;
  white-space: nowrap;
}
.badge b { color: var(--text); }
.badge.green { border-color: #1f5130; color: var(--green); }
.badge.amber { border-color: #53431c; color: var(--amber); }
.badge.red { border-color: #5f2926; color: var(--red); }
.badge.blue { border-color: #1f3b5c; color: var(--blue); }
.badge.cyan { border-color: #1d4e55; color: var(--cyan); }
.badge.purple { border-color: #46305f; color: var(--purple); }
.badge.gray { border-color: #354050; color: var(--muted); }

.toolbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin: 0 0 14px;
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: 12px;
  background: #0f141d;
}
.btn {
  appearance: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  min-height: 36px;
  padding: 7px 13px;
  border: 1px solid var(--border);
  border-radius: 9px;
  background: var(--panel-2);
  color: var(--text);
  font: inherit;
  font-size: 13px;
  font-weight: 650;
  cursor: pointer;
}
.btn:hover { border-color: #3b4a60; background: var(--panel-3); }
.btn.primary { border-color: #1f6feb; background: #1f6feb; color: #fff; }
.btn.primary:hover { background: #2b7bf0; }
.btn:disabled { opacity: .55; cursor: wait; }
.save-state {
  color: var(--muted);
  font-size: 13px;
}
.save-state.ok { color: var(--green); }
.save-state.warn { color: var(--amber); }
.save-state.dirty { color: var(--amber); }
.hint {
  color: var(--muted);
  font-size: 12px;
}
.hint code {
  padding: 1px 5px;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: #0b0f16;
}

.table-shell {
  border: 1px solid var(--border);
  border-radius: 14px;
  background: var(--panel);
  box-shadow: 0 18px 50px rgba(0, 0, 0, .28);
  overflow: auto;
}
table {
  width: 100%;
  min-width: 1180px;
  border-collapse: separate;
  border-spacing: 0;
}
thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  padding: 12px 14px;
  border-bottom: 1px solid var(--border);
  background: #151c28;
  color: var(--muted);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: .08em;
  text-align: left;
  text-transform: uppercase;
  white-space: nowrap;
}
tbody td {
  padding: 13px 14px;
  border-bottom: 1px solid var(--border-soft);
  vertical-align: top;
}
tbody tr:last-child td { border-bottom: 0; }
tbody tr:hover td { background: #151d2a; }
.name {
  min-width: 190px;
  color: var(--text);
  font-weight: 700;
}
.ru {
  min-width: 190px;
  color: var(--green);
  font-weight: 700;
}
.alt {
  min-width: 170px;
  color: var(--text-soft);
  font-size: 13px;
}
.ctx {
  min-width: 260px;
  max-width: 360px;
  color: var(--text-soft);
  font-size: 13px;
}
.notes {
  min-width: 250px;
  max-width: 380px;
  color: var(--text-soft);
  font-size: 13px;
}
.review {
  min-width: 130px;
  color: var(--muted);
  font-size: 13px;
}
.url { white-space: nowrap; }
a {
  color: var(--accent);
  text-decoration: none;
  border-bottom: 1px solid transparent;
}
a:hover { border-bottom-color: var(--accent); }
.flag, .status {
  display: inline-flex;
  align-items: center;
  padding: 3px 8px;
  border: 1px solid var(--border);
  border-radius: 7px;
  background: #0f141d;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: .02em;
  white-space: nowrap;
}
.flag + .flag { margin-left: 4px; }
.flag.red, .status.red { border-color: #5f2926; color: var(--red); background: #251313; }
.flag.amber, .status.amber { border-color: #53431c; color: var(--amber); background: #241d0d; }
.flag.green, .status.green { border-color: #1f5130; color: var(--green); background: #0f1f15; }
.flag.blue, .status.blue { border-color: #1f3b5c; color: var(--blue); background: #0e1826; }
.flag.cyan, .status.cyan { border-color: #1d4e55; color: var(--cyan); background: #0c1d20; }
.flag.purple, .status.purple { border-color: #46305f; color: var(--purple); background: #1b1126; }
.flag.gray, .status.gray { border-color: #354050; color: var(--muted); background: #121820; }
.empty { color: #4d5a6b; }

textarea.edit, select.edit {
  display: block;
  width: 100%;
  min-width: 160px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: #0c1119;
  color: var(--text);
  font: inherit;
  font-size: 14px;
  line-height: 1.35;
  padding: 8px 10px;
  transition: border-color .12s ease, box-shadow .12s ease;
}
textarea.edit { resize: vertical; min-height: 44px; overflow: hidden; }
textarea.edit.ru-edit { color: var(--green); font-weight: 650; }
textarea.edit.review-edit { min-height: 38px; color: var(--text-soft); font-size: 13px; }
select.edit {
  min-height: 36px;
  color: var(--text-soft);
  cursor: pointer;
}
textarea.edit:focus, select.edit:focus {
  outline: none;
  border-color: var(--accent);
  box-shadow: 0 0 0 3px rgba(108, 182, 255, .16);
}
tr.changed td { background: #1a2418; }
.footer {
  margin-top: 14px;
  color: var(--muted);
  font-size: 12px;
}
@media (max-width: 760px) {
  body { padding: 22px 14px 40px; }
  .table-shell { border-radius: 10px; }
  .toolbar { position: static; }
}
"""

JS = r"""
const ORIGINAL_ROWS = __ROWS_JSON__;
const KEY_COLUMN = __KEY_COLUMN__;
const CSV_FILENAME = __CSV_FILENAME__;
const SAVE_TOKEN = __SAVE_TOKEN__;
let dirty = false;

function setState(text, cls) {
  const el = document.getElementById('saveState');
  if (!el) return;
  el.textContent = text;
  el.className = 'save-state' + (cls ? ' ' + cls : '');
}

function markDirty() {
  let anyChanged = false;
  document.querySelectorAll('tbody tr').forEach(tr => {
    const idx = Number(tr.dataset.index);
    const changed = [...tr.querySelectorAll('[data-col]')].some(el => {
      return String(el.value) !== String((ORIGINAL_ROWS[idx] || {})[el.dataset.col] ?? '');
    });
    tr.classList.toggle('changed', changed);
    if (changed) anyChanged = true;
  });
  dirty = anyChanged;
  setState(
    anyChanged ? 'Есть несохранённые изменения' : 'Все изменения сохранены',
    anyChanged ? 'dirty' : 'ok'
  );
}

function autoresize(el) {
  if (!el || el.tagName !== 'TEXTAREA') return;
  el.style.height = 'auto';
  el.style.height = (el.scrollHeight + 2) + 'px';
}

function collectRows() {
  return [...document.querySelectorAll('tbody tr')].map((tr, i) => {
    const row = Object.assign({}, ORIGINAL_ROWS[i] || {});
    tr.querySelectorAll('[data-col]').forEach(el => {
      row[el.dataset.col] = el.value;
    });
    return row;
  });
}

function csvEscape(value) {
  const s = value == null ? '' : String(value);
  return /[",\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
}

function downloadCsv() {
  const rows = collectRows();
  const columns = Object.keys(ORIGINAL_ROWS[0] || rows[0] || {});
  const lines = [
    columns.map(csvEscape).join(','),
    ...rows.map(row => columns.map(c => csvEscape(row[c])).join(','))
  ];
  const blob = new Blob([lines.join('\r\n')], {type: 'text/csv;charset=utf-8'});
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = CSV_FILENAME || 'review.csv';
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

function approveDrafts() {
  let count = 0;
  document.querySelectorAll('select.status-select').forEach(el => {
    if (el.value === 'DRAFT') {
      el.value = 'APPROVED';
      count += 1;
    }
  });
  if (count) {
    markDirty();
    setState('DRAFT → APPROVED: ' + count + ' строк. Не забудь сохранить.', 'dirty');
  } else {
    setState('Нет строк со статусом DRAFT.', 'ok');
  }
}

async function save() {
  const btn = document.getElementById('saveBtn');
  if (btn) btn.disabled = true;
  const rows = collectRows();
  if (location.protocol === 'file:') {
    downloadCsv();
    dirty = false;
    setState('Файл открыт локально — CSV скачан. Замени файл вручную.', 'warn');
    if (btn) btn.disabled = false;
    return;
  }
  try {
    const res = await fetch('save', {
      method: 'POST',
      headers: {'Content-Type': 'application/json', 'X-Review-Token': SAVE_TOKEN},
      body: JSON.stringify({key_column: KEY_COLUMN, rows})
    });
    if (!res.ok) throw new Error(await res.text());
    const data = await res.json();
    rows.forEach((row, i) => { ORIGINAL_ROWS[i] = Object.assign({}, row); });
    dirty = false;
    document.querySelectorAll('tr.changed').forEach(tr => tr.classList.remove('changed'));
    setState(
      'Сохранено в CSV: ' + (data.changed_cells ?? 0) + ' изменений, ' + (data.saved ?? rows.length) + ' строк',
      'ok'
    );
  } catch (err) {
    downloadCsv();
    dirty = false;
    setState('Сервер не запущен — CSV скачан. Замени файл вручную.', 'warn');
  } finally {
    if (btn) btn.disabled = false;
  }
}

document.addEventListener('DOMContentLoaded', () => {
  document.querySelectorAll('textarea.edit').forEach(el => {
    autoresize(el);
    el.addEventListener('input', () => { autoresize(el); markDirty(); });
  });
  document.querySelectorAll('select.edit').forEach(el => {
    el.addEventListener('change', markDirty);
  });
  const saveBtn = document.getElementById('saveBtn');
  if (saveBtn) saveBtn.addEventListener('click', save);
  const dlBtn = document.getElementById('downloadBtn');
  if (dlBtn) dlBtn.addEventListener('click', downloadCsv);
  const approveBtn = document.getElementById('approveDraftsBtn');
  if (approveBtn) approveBtn.addEventListener('click', approveDrafts);
  document.addEventListener('keydown', e => {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 's') {
      e.preventDefault();
      save();
    }
  });
  window.addEventListener('beforeunload', e => {
    if (dirty) {
      e.preventDefault();
      e.returnValue = '';
    }
  });
});
"""


def esc(value: object) -> str:
    return html.escape("" if value is None else str(value))


def default_columns(all_columns: list[str]) -> list[str]:
    hidden = {"items", "item_count", "example_line", "lore_en", "lore_ru", "id", "base_id"}
    return [c for c in all_columns if c not in hidden]


def build_html(
    rows: list[dict[str, str]],
    *,
    title: str,
    subtitle: str = "",
    columns: list[str] | None = None,
    flag_column: str = "flags",
    status_column: str = "status",
    link_column: str = "wiki_url",
    name_column: str = "",
    ru_column: str = "",
    editable: bool = True,
    save_token: str = "",
    filename: str = "",
    key_column: str = "",
) -> str:
    if not rows:
        raise ValueError("rows is empty")

    all_columns = list(rows[0].keys())
    columns = columns or default_columns(all_columns)
    name_col = name_column or (
        "name_en" if "name_en" in all_columns
        else "term_en" if "term_en" in all_columns
        else columns[0]
    )
    ru_col = ru_column or (
        "ru_draft" if "ru_draft" in all_columns
        else "term_ru" if "term_ru" in all_columns
        else ""
    )
    key_col = key_column or name_col

    status_counts = Counter()
    flag_counts = Counter()
    for row in rows:
        if status_column in row and (row[status_column] or "").strip():
            status_counts[(row[status_column] or "").strip()] += 1
        if flag_column in row:
            for flag in filter(None, (row[flag_column] or "").split(",")):
                flag_counts[flag.strip()] += 1

    # status options: current values + standard review values
    current_statuses = [s for s in status_counts if s]
    status_options = []
    for s in STATUS_OPTIONS + current_statuses:
        if s not in status_options:
            status_options.append(s)

    rows_json = json.dumps(rows, ensure_ascii=False).replace("</", "<\\/")
    js = (
        JS.replace("__ROWS_JSON__", rows_json)
        .replace("__KEY_COLUMN__", json.dumps(key_col, ensure_ascii=False))
        .replace("__CSV_FILENAME__", json.dumps(filename or "review.csv", ensure_ascii=False))
        .replace("__SAVE_TOKEN__", json.dumps(save_token, ensure_ascii=False))
    )

    out: list[str] = []
    out.append("<!doctype html>")
    out.append('<html lang="ru">')
    out.append("<head>")
    out.append('<meta charset="utf-8">')
    out.append('<meta name="viewport" content="width=device-width, initial-scale=1">')
    out.append('<meta name="color-scheme" content="dark">')
    out.append(f"<title>{esc(title)}</title>")
    out.append(f"<style>{CSS}</style>")
    out.append("</head>")
    out.append("<body>")
    out.append('<div class="wrap">')
    out.append('<div class="eyebrow">SkyTranslate · review sheet</div>')
    out.append(f"<h1>{esc(title)}</h1>")
    if subtitle:
        out.append(f'<p class="sub">{subtitle}</p>')

    out.append('<div class="summary">')
    out.append(f'<span class="badge"><b>{len(rows)}</b> строк</span>')
    for status, count in sorted(status_counts.items()):
        cls = STATUS_CLASS.get(status, "gray")
        out.append(f'<span class="badge {cls}"><b>{count}</b> {esc(status)}</span>')
    for flag, count in sorted(flag_counts.items()):
        cls = FLAG_CLASS.get(flag, "gray")
        out.append(f'<span class="badge {cls}"><b>{count}</b> {esc(flag)}</span>')
    out.append("</div>")

    if editable:
        out.append('<div class="toolbar">')
        out.append('<button class="btn primary" id="saveBtn" type="button">Сохранить</button>')
        out.append('<button class="btn" id="downloadBtn" type="button">Скачать CSV</button>')
        out.append('<button class="btn" id="approveDraftsBtn" type="button">DRAFT → APPROVED</button>')
        out.append('<span class="save-state" id="saveState">Все изменения сохранены</span>')
        out.append('<span class="hint">Ctrl+S — сохранить. Автосохранение работает через <code>tools/review_server.py</code>; без сервера кнопка скачает CSV.</span>')
        out.append("</div>")

    out.append('<div class="table-shell">')
    out.append(f'<table data-key-column="{esc(key_col)}">')
    out.append("<thead><tr>")
    for col in columns:
        out.append(f"<th>{esc(col)}</th>")
    out.append("</tr></thead>")
    out.append("<tbody>")

    for idx, row in enumerate(rows):
        out.append(
            f'<tr data-index="{idx}" data-key="{esc(row.get(key_col, ""))}">'
        )
        for col in columns:
            value = row.get(col, "") or ""
            if col == name_col:
                out.append(f'<td class="name">{esc(value)}</td>')
            elif col == ru_col and editable:
                out.append(
                    f'<td class="ru"><textarea class="edit ru-edit" data-col="{esc(col)}" '
                    f'rows="1" spellcheck="false">{esc(value)}</textarea></td>'
                )
            elif col == ru_col:
                out.append(f'<td class="ru">{esc(value) if value else "<span class=\'empty\'>—</span>"}</td>')
            elif col == status_column and editable:
                out.append('<td><select class="edit status-select" data-col="' + esc(col) + '">')
                if not value:
                    out.append('<option value="" selected>—</option>')
                for option in status_options:
                    selected = " selected" if option == value else ""
                    out.append(f'<option value="{esc(option)}"{selected}>{esc(option)}</option>')
                out.append("</select></td>")
            elif col == status_column:
                if value:
                    cls = STATUS_CLASS.get(value, "gray")
                    out.append(f'<td><span class="status {cls}">{esc(value)}</span></td>')
                else:
                    out.append('<td><span class="empty">—</span></td>')
            elif col == "review" and editable:
                out.append(
                    f'<td class="review"><textarea class="edit review-edit" data-col="review" '
                    f'rows="1" spellcheck="false">{esc(value)}</textarea></td>'
                )
            elif col == flag_column:
                flags = [f.strip() for f in value.split(",") if f.strip()]
                if flags:
                    out.append("<td>" + "".join(
                        f'<span class="flag {FLAG_CLASS.get(flag, "gray")}">{esc(flag)}</span>'
                        for flag in flags
                    ) + "</td>")
                else:
                    out.append('<td><span class="empty">—</span></td>')
            elif col == link_column and value:
                out.append(f'<td class="url"><a href="{esc(value)}" target="_blank" rel="noopener">открыть</a></td>')
            elif col == "review":
                out.append(f'<td class="review">{esc(value) if value else "<span class=\'empty\'>—</span>"}</td>')
            elif col in {"wiki_context", "notes"}:
                cls = "ctx" if col == "wiki_context" else "notes"
                out.append(f'<td class="{cls}">{esc(value)}</td>')
            elif col == "alternatives":
                out.append(f'<td class="alt">{esc(value)}</td>')
            else:
                out.append(f"<td>{esc(value)}</td>")
        out.append("</tr>")

    out.append("</tbody></table></div>")
    generated = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
    if editable:
        out.append(f'<div class="footer">Сгенерировано {generated}. Правки сохраняются в CSV; эта страница — редактор поверх него.</div>')
        out.append(f"<script>{js}</script>")
    else:
        out.append(f'<div class="footer">Сгенерировано {generated}. Страница только для чтения.</div>')
    out.append("</div></body></html>")
    return "\n".join(out)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv_path", help="Input CSV")
    parser.add_argument("html_path", help="Output HTML")
    parser.add_argument("--title", default="SkyTranslate — review")
    parser.add_argument("--subtitle", default="")
    parser.add_argument(
        "--columns",
        default="",
        help="Comma-separated columns to show. Default: all except technical columns.",
    )
    parser.add_argument("--flag-column", default="flags")
    parser.add_argument("--status-column", default="status")
    parser.add_argument("--link-column", default="wiki_url")
    parser.add_argument("--name-column", default="")
    parser.add_argument("--ru-column", default="")
    parser.add_argument("--readonly", action="store_true", help="Disable editing")
    args = parser.parse_args()

    with open(args.csv_path, encoding="utf-8-sig", newline="") as f:
        rows = list(csv.DictReader(f))

    columns = [c.strip() for c in args.columns.split(",") if c.strip()] or None
    html_text = build_html(
        rows,
        title=args.title,
        subtitle=args.subtitle,
        columns=columns,
        flag_column=args.flag_column,
        status_column=args.status_column,
        link_column=args.link_column,
        name_column=args.name_column,
        ru_column=args.ru_column,
        editable=not args.readonly,
        filename=os.path.basename(args.csv_path),
    )
    with open(args.html_path, "w", encoding="utf-8") as f:
        f.write(html_text)
    print(f"wrote {args.html_path} ({len(rows)} rows, {os.path.getsize(args.html_path)} bytes)")


if __name__ == "__main__":
    main()
