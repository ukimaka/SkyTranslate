#!/usr/bin/env python3
"""SkyTranslate Studio — local multi-file editor for data/items_by_category/*.csv.

Loads all category CSVs (items, NPCs, mobs, etc.), ability_names.csv, and
glossary_draft.csv, serves a fast dark-mode web UI on http://127.0.0.1:8765/,
and writes edits atomically back into the corresponding CSV files.

Usage:
    python3 tools/translate_studio.py
    python3 tools/translate_studio.py --port 8766 --no-browser

If the preferred port is busy, the launcher automatically tries the next
10 ports and prints the actual URL. If an existing Studio already answers on
that port, it opens it instead of starting a second copy.
"""

from __future__ import annotations

import argparse
import bisect
import csv
import errno
import json
import os
import re
import secrets
import sys
import tempfile
import threading
import urllib.error
import urllib.request
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

ROOT_DIR = Path(__file__).resolve().parent.parent
DEFAULT_CATEGORY_DIR = ROOT_DIR / "data" / "items_by_category"
DEFAULT_GLOSSARY = ROOT_DIR / "data" / "glossary_draft.csv"
HTML_PATH = Path(__file__).resolve().parent / "translate_studio.html"
STATE_FILENAME = ".studio_state.json"

CORE_GLOSSARY_RULES = [
    {
        "term_en": "Mithril",
        "term_ru": "Мифрил / мифриловый",
        "status": "APPROVED",
        "notes": "Строго с одной «л» во всех формах (Мифриловая кирка, Зачарованный мифрил).",
    },
    {
        "term_en": "Glacite Powder",
        "term_ru": "Гласитовая пыль",
        "status": "APPROVED",
        "notes": "Утверждённый глоссарий: именно гласитовая.",
    },
    {
        "term_en": "Brass",
        "term_ru": "Латунь",
        "status": "APPROVED",
        "notes": "Валюта Сада (не медяки и не Copper).",
    },
    {
        "term_en": "LEGENDARY DUNGEON SWORD",
        "term_ru": "ЛЕГЕНДАРНЫЙ МЕЧ ПОДЗЕМЕЛИЙ",
        "status": "APPROVED",
        "notes": "Шаблон тултипов: [РЕДКОСТЬ] [ТИП ПРЕДМЕТА] ПОДЗЕМЕЛИЙ.",
    },
    {
        "term_en": "Wolfhound Armor",
        "term_ru": "Броня волкодава",
        "status": "APPROVED",
        "notes": "Утверждённый глоссарий.",
    },
]

EDITABLE_ITEM_FIELDS = {"ru_name", "name_status", "ru_lore", "lore_status"}
EDITABLE_ABILITY_FIELDS = {"ru_name"}

# --- extra CSV files shown as separate tabs -------------------------------
# Every project CSV not covered by the category/ability editors gets its own
# tab. Rows are fetched on demand (metadata only in bootstrap) so the large
# catalog snapshots (50k+ rows) never bloat the initial payload.
EXTRA_SCHEMAS = {
    "stats": {
        "primary": ["english"],
        "preview": ["russian"],
        "status": None,
        "key": ["category", "english"],
        "editable": ["russian", "alt_russian", "icon", "base", "cap", "note"],
        "heavy_fields": None,
        "note": "category и english — ключи строки (на них ссылается мод), они не редактируются.",
    },
}

# Only SkyBlock_stats.csv needs the generic loader: it lives in the category
# dir but has no id/name_en columns. Every other file in items_by_category/
# is already an editable category tab or the abilities editor.
EXTRA_FILE_DEFS = [
    {"id": "skyblock-stats", "label": "SkyBlock Stats", "path": "category:SkyBlock_stats.csv", "schema": "stats"},
]



_ABILITY_SUFFIX_RE = re.compile(r"\s*\(\d+/\d+\)\s*$")


def _ability_core(name: str) -> str:
    return _ABILITY_SUFFIX_RE.sub("", str(name or "")).strip()


def _replace_ability_refs(text: str, old_name: str, new_name: str) -> tuple[str, bool]:
    """Replace an ability reference inside free text (lore/example_line).

    A suffixed full name (``Full Set Bonus: Battalion (0/4)``) is replaced
    verbatim. A bare ability name is replaced only in structured contexts
    (``Full Set Bonus: X (0/4)``, ``Ability: X  LEFT CLICK``, standalone
    lines) so renaming ``Absorption`` never rewrites ``Absorption Potion``.
    """
    source = str(text or "")
    if not source or not old_name:
        return source, False
    old_core = _ability_core(old_name)
    new_core = _ability_core(new_name)
    has_suffix = old_core != old_name
    changed = False
    out_lines: list[str] = []
    for line in source.splitlines(keepends=True):
        new_line = line
        if has_suffix and old_name in line:
            new_line = line.replace(old_name, new_name)
        elif old_core:
            pattern_set = re.compile(
                r"((?:Full Set Bonus|Tiered Bonus|Set Bonus):\s*)"
                + re.escape(old_core)
                + r"(\s*\(\d+/\d+\))",
                re.IGNORECASE,
            )
            new_line = pattern_set.sub(
                lambda m: f"{m.group(1)}{new_core}{m.group(2)}", line
            )
            if new_line == line:
                pattern_ability = re.compile(
                    r"(Ability:\s*)"
                    + re.escape(old_core)
                    + r"(?=\s{2,}|\s+(?:LEFT|RIGHT) CLICK\b|$|\r?\n)",
                    re.IGNORECASE,
                )
                new_line = pattern_ability.sub(
                    lambda m: f"{m.group(1)}{new_core}", line
                )
            if new_line == line and line.strip() == old_name:
                new_line = line.replace(old_name, new_name)
        if new_line != line:
            changed = True
        out_lines.append(new_line)
    return "".join(out_lines), changed


def _ability_item_tokens(items: str) -> list[str]:
    return [token.strip() for token in str(items or "").split(";") if token.strip()]


def _ability_is_paired(tokens: list[str]) -> bool:
    return (
        len(tokens) >= 2
        and len(tokens) % 2 == 0
        and all(token.isdigit() for token in tokens[1::2])
        and not any(token.isdigit() for token in tokens[0::2])
    )


def _derive_item_count(items: str) -> int:
    tokens = _ability_item_tokens(items)
    if not tokens:
        return 0
    return len(tokens) // 2 if _ability_is_paired(tokens) else len(tokens)


def _ability_item_ids(items: str) -> list[str]:
    tokens = _ability_item_tokens(items)
    if _ability_is_paired(tokens):
        ids = tokens[0::2]
    else:
        ids = tokens
    seen: list[str] = []
    for token in ids:
        base = token.split(";")[0].strip()
        if base and base not in seen:
            seen.append(base)
    return seen


class StudioStore:
    """In-memory store backed by atomic writes to category CSVs."""

    def __init__(self, category_dir: Path, glossary_path: Path) -> None:
        self.category_dir = category_dir
        self.glossary_path = glossary_path
        self.state_path = category_dir / STATE_FILENAME
        self.lock = threading.RLock()

        # file -> {fieldnames, has_bom, rows}
        self.item_files: dict[str, dict] = {}
        self.ability_file: dict | None = None
        self.extra_files: dict[str, dict] = {}
        self.glossary: list[dict] = []
        self.unlinked_names: set[str] = set()
        self.unlinked_lores: set[str] = set()

        self.reload()

    @staticmethod
    def _read_csv(path: Path) -> tuple[list[str], bool, list[dict[str, str]]]:
        raw = path.read_bytes()
        has_bom = raw.startswith(b"\xef\xbb\xbf")
        text = raw.decode("utf-8-sig")
        reader = csv.DictReader(text.splitlines(keepends=True))
        fieldnames = list(reader.fieldnames or [])
        rows: list[dict[str, str]] = []
        for row in reader:
            cleaned = {k: (v if v is not None else "") for k, v in row.items() if k is not None}
            rows.append(cleaned)
        return fieldnames, has_bom, rows

    @staticmethod
    def _write_csv_atomic(
        path: Path,
        fieldnames: list[str],
        rows: list[dict[str, str]],
        has_bom: bool = False,
    ) -> None:
        encoding = "utf-8-sig" if has_bom else "utf-8"
        fd, tmp_name = tempfile.mkstemp(
            prefix=path.name + ".",
            suffix=".tmp",
            dir=str(path.parent),
        )
        os.close(fd)
        try:
            with open(tmp_name, "w", encoding=encoding, newline="") as fh:
                writer = csv.DictWriter(
                    fh,
                    fieldnames=fieldnames,
                    lineterminator="\r\n",
                    quoting=csv.QUOTE_MINIMAL,
                    extrasaction="ignore",
                )
                writer.writeheader()
                writer.writerows(rows)
            os.replace(tmp_name, path)
        finally:
            if os.path.exists(tmp_name):
                os.unlink(tmp_name)

    def _load_state(self) -> None:
        self.unlinked_names = set()
        self.unlinked_lores = set()
        if not self.state_path.is_file():
            return
        try:
            data = json.loads(self.state_path.read_text(encoding="utf-8"))
            self.unlinked_names = set(data.get("unlinked_names", []))
            self.unlinked_lores = set(data.get("unlinked_lores", []))
        except Exception:
            pass

    def _save_state(self) -> None:
        payload = {
            "unlinked_names": sorted(self.unlinked_names),
            "unlinked_lores": sorted(self.unlinked_lores),
        }
        fd, tmp_name = tempfile.mkstemp(
            prefix=STATE_FILENAME + ".",
            suffix=".tmp",
            dir=str(self.category_dir),
        )
        os.close(fd)
        try:
            with open(tmp_name, "w", encoding="utf-8") as fh:
                json.dump(payload, fh, ensure_ascii=False, indent=2)
            os.replace(tmp_name, self.state_path)
        finally:
            if os.path.exists(tmp_name):
                os.unlink(tmp_name)

    def reload(self) -> None:
        with self.lock:
            self.item_files = {}
            self.ability_file = None
            for path in sorted(self.category_dir.glob("*.csv")):
                fieldnames, has_bom, rows = self._read_csv(path)
                if path.name == "ability_names.csv":
                    self.ability_file = {
                        "file": path.name,
                        "path": path,
                        "fieldnames": fieldnames,
                        "has_bom": has_bom,
                        "rows": rows,
                    }
                elif "id" in fieldnames and "name_en" in fieldnames:
                    self.item_files[path.name] = {
                        "file": path.name,
                        "path": path,
                        "fieldnames": fieldnames,
                        "has_bom": has_bom,
                        "rows": rows,
                    }

            self.glossary = list(CORE_GLOSSARY_RULES)
            seen_terms = {g["term_en"].lower() for g in self.glossary}
            if self.glossary_path.is_file():
                _, _, grows = self._read_csv(self.glossary_path)
                for row in grows:
                    term_en = (row.get("term_en") or "").strip()
                    if not term_en or term_en.lower() in seen_terms:
                        continue
                    seen_terms.add(term_en.lower())
                    self.glossary.append(
                        {
                            "term_en": term_en,
                            "term_ru": (row.get("term_ru") or "").strip(),
                            "status": (row.get("status") or "").strip(),
                            "variants": (row.get("variants") or "").strip(),
                            "notes": (row.get("notes") or "").strip(),
                        }
                    )

            self._load_extra_files()
            self._load_state()

    def _resolve_extra_path(self, raw_path: str) -> Path:
        if raw_path == "glossary":
            return self.glossary_path
        if raw_path.startswith("category:"):
            return self.category_dir / raw_path.split(":", 1)[1]
        return ROOT_DIR / raw_path

    def _load_extra_files(self) -> None:
        self.extra_files = {}
        loaded_paths = set()
        if self.ability_file:
            loaded_paths.add(self.ability_file["path"].resolve())
        for info in self.item_files.values():
            loaded_paths.add(info["path"].resolve())
        for definition in EXTRA_FILE_DEFS:
            path = self._resolve_extra_path(definition["path"])
            if not path.is_file():
                continue
            try:
                resolved = path.resolve()
            except OSError:
                resolved = path
            if resolved in loaded_paths:
                continue
            fieldnames, has_bom, rows = self._read_csv(path)
            if not fieldnames:
                continue
            schema = EXTRA_SCHEMAS[definition["schema"]]

            def first_present(options):
                for option in options:
                    if option in fieldnames:
                        return option
                return None

            primary = first_present(schema["primary"]) or fieldnames[0]
            preview = first_present(schema["preview"])
            status_col = schema["status"] if schema["status"] in fieldnames else None
            key_cols = [c for c in schema["key"] if c in fieldnames] or [fieldnames[0]]
            editable = [c for c in schema["editable"] if c in fieldnames]
            status_options: dict[str, list[str]] = {}
            for column in ("status", "name_status", "lore_status"):
                if column not in fieldnames:
                    continue
                values: list[str] = []
                seen_values: set[str] = set()
                for row in rows:
                    value = (row.get(column, "") or "").strip()
                    if value and value not in seen_values:
                        seen_values.add(value)
                        values.append(value)
                    if len(values) >= 24:
                        break
                status_options[column] = values
            self.extra_files[definition["id"]] = {
                "id": definition["id"],
                "label": definition["label"],
                "schema": definition["schema"],
                "note": schema["note"],
                "file": path.name,
                "path": path,
                "fieldnames": fieldnames,
                "has_bom": has_bom,
                "rows": rows,
                "primary": primary,
                "preview": preview,
                "status_col": status_col,
                "key_cols": key_cols,
                "editable": editable,
                "heavy_fields": schema["heavy_fields"],
                "status_options": status_options,
            }

    def extra_files_meta(self) -> list[dict]:
        meta: list[dict] = []
        for definition in EXTRA_FILE_DEFS:
            info = self.extra_files.get(definition["id"])
            if not info:
                continue
            meta.append(
                {
                    "id": info["id"],
                    "label": info["label"],
                    "schema": info["schema"],
                    "note": info["note"],
                    "file": info["file"],
                    "total": len(info["rows"]),
                    "columns": info["fieldnames"],
                    "primary": info["primary"],
                    "preview": info["preview"],
                    "status_col": info["status_col"],
                    "key": info["key_cols"],
                    "editable_fields": info["editable"],
                    "editable": bool(info["editable"]),
                    "heavy": bool(info["heavy_fields"]),
                    "status_options": info["status_options"],
                }
            )
        return meta

    def bootstrap_payload(self) -> dict:
        with self.lock:
            items: list[dict] = []
            files_meta: list[dict] = []
            for fname, info in sorted(self.item_files.items()):
                rows = info["rows"]
                tr_names = 0
                tr_lores = 0
                has_lore = 0
                for idx, row in enumerate(rows):
                    if (row.get("ru_name") or "").strip():
                        tr_names += 1
                    if (row.get("lore_en") or "").strip():
                        has_lore += 1
                    if (row.get("ru_lore") or "").strip():
                        tr_lores += 1
                    items.append(
                        {
                            "file": fname,
                            "row_idx": idx,
                            "uid": f"{fname}::{row.get('id', '')}::{idx}",
                            "link_key": f"{fname}::{row.get('id', '')}",
                            "id": row.get("id", ""),
                            "base_id": row.get("base_id", ""),
                            "name_en": row.get("name_en", ""),
                            "kind": row.get("kind", ""),
                            "category": row.get("category", ""),
                            "tags": row.get("tags", ""),
                            "variants": row.get("variants", ""),
                            "tier": row.get("tier", ""),
                            "ru_name": row.get("ru_name", ""),
                            "name_status": row.get("name_status", ""),
                            "lore_en": row.get("lore_en", ""),
                            "ru_lore": row.get("ru_lore", ""),
                            "lore_status": row.get("lore_status", ""),
                            "wiki_url": row.get("wiki_url", ""),
                        }
                    )
                files_meta.append(
                    {
                        "file": fname,
                        "total": len(rows),
                        "translated_names": tr_names,
                        "has_lore": has_lore,
                        "translated_lores": tr_lores,
                    }
                )

            abilities: list[dict] = []
            if self.ability_file:
                for idx, row in enumerate(self.ability_file["rows"]):
                    abilities.append(
                        {
                            "file": self.ability_file["file"],
                            "row_idx": idx,
                            "name_en": row.get("name_en", ""),
                            "ru_name": row.get("ru_name", ""),
                            "items": row.get("items", ""),
                            "item_count": row.get("item_count", ""),
                            "example_line": row.get("example_line", ""),
                        }
                    )

            return {
                "items": items,
                "files": files_meta,
                "abilities": abilities,
                "glossary": self.glossary,
                "unlinked_names": sorted(self.unlinked_names),
                "unlinked_lores": sorted(self.unlinked_lores),
                "extra_files": self.extra_files_meta(),
            }

    def save_updates(self, updates: list[dict]) -> dict:
        with self.lock:
            touched_item_files: set[str] = set()
            touched_extra_files: set[str] = set()
            touched_ability = False
            changed_rows = 0
            changed_cells = 0

            for upd in updates:
                if not isinstance(upd, dict):
                    continue
                kind = upd.get("kind", "item")
                fname = upd.get("file", "")
                row_idx = upd.get("row_idx")
                fields = upd.get("fields") or {}
                if not isinstance(fields, dict):
                    continue

                if kind == "ability":
                    if not self.ability_file or fname != self.ability_file["file"]:
                        continue
                    rows = self.ability_file["rows"]
                    if not isinstance(row_idx, int) or not (0 <= row_idx < len(rows)):
                        continue
                    target = rows[row_idx]
                    expected_en = upd.get("name_en")
                    if expected_en is not None and target.get("name_en", "") != expected_en:
                        continue
                    row_changed = False
                    for k, v in fields.items():
                        if k not in EDITABLE_ABILITY_FIELDS:
                            continue
                        val = "" if v is None else str(v)
                        if target.get(k, "") != val:
                            target[k] = val
                            changed_cells += 1
                            row_changed = True
                    if row_changed:
                        changed_rows += 1
                        touched_ability = True
                elif kind == "extra":
                    info = self.extra_files.get(fname)
                    if not info:
                        continue
                    rows = info["rows"]
                    if not isinstance(row_idx, int) or not (0 <= row_idx < len(rows)):
                        continue
                    target = rows[row_idx]
                    expected_key = upd.get("key")
                    if isinstance(expected_key, dict):
                        mismatch = False
                        for column, expected_value in expected_key.items():
                            if column not in target:
                                continue
                            if str(target.get(column, "") or "") != str(expected_value or ""):
                                mismatch = True
                                break
                        if mismatch:
                            continue
                    row_changed = False
                    editable = set(info["editable"])
                    for k, v in fields.items():
                        if k not in editable:
                            continue
                        val = "" if v is None else str(v)
                        if target.get(k, "") != val:
                            target[k] = val
                            changed_cells += 1
                            row_changed = True
                    if row_changed:
                        changed_rows += 1
                        touched_extra_files.add(fname)
                else:
                    info = self.item_files.get(fname)
                    if not info:
                        continue
                    rows = info["rows"]
                    if not isinstance(row_idx, int) or not (0 <= row_idx < len(rows)):
                        continue
                    target = rows[row_idx]
                    expected_id = upd.get("id")
                    if expected_id is not None and target.get("id", "") != expected_id:
                        continue
                    row_changed = False
                    for k, v in fields.items():
                        if k not in EDITABLE_ITEM_FIELDS:
                            continue
                        val = "" if v is None else str(v)
                        if target.get(k, "") != val:
                            target[k] = val
                            changed_cells += 1
                            row_changed = True
                    if row_changed:
                        changed_rows += 1
                        touched_item_files.add(fname)

            for fname in sorted(touched_item_files):
                info = self.item_files[fname]
                self._write_csv_atomic(
                    info["path"],
                    info["fieldnames"],
                    info["rows"],
                    has_bom=info["has_bom"],
                )

            if touched_ability and self.ability_file:
                self._write_csv_atomic(
                    self.ability_file["path"],
                    self.ability_file["fieldnames"],
                    self.ability_file["rows"],
                    has_bom=self.ability_file["has_bom"],
                )

            for extra_id in sorted(touched_extra_files):
                info = self.extra_files[extra_id]
                self._write_csv_atomic(
                    info["path"],
                    info["fieldnames"],
                    info["rows"],
                    has_bom=info["has_bom"],
                )

            written_files = (
                sorted(touched_item_files)
                + [self.extra_files[eid]["file"] for eid in sorted(touched_extra_files)]
                + ([self.ability_file["file"]] if touched_ability and self.ability_file else [])
            )
            return {
                "ok": True,
                "changed_rows": changed_rows,
                "changed_cells": changed_cells,
                "written_files": written_files,
            }

    def _extra_info(self, file_id: str) -> dict:
        info = self.extra_files.get(str(file_id or ""))
        if not info:
            raise ValueError(f"Файл не найден: {file_id!r}")
        return info

    @staticmethod
    def _extra_key_of(info: dict, row: dict) -> dict:
        return {column: (row.get(column, "") or "") for column in info["key_cols"]}

    def extra_query(self, file_id: str, query: str = "", offset: int = 0, limit: int = 100) -> dict:
        with self.lock:
            info = self._extra_info(file_id)
            limit = max(1, min(int(limit or 100), 500))
            offset = max(0, int(offset or 0))
            needle = str(query or "").strip().lower()
            search_columns = info["heavy_fields"] or info["fieldnames"]
            search_columns = [c for c in search_columns if c in info["fieldnames"]]
            indices: list[int] = []
            for index, row in enumerate(info["rows"]):
                if not needle:
                    indices.append(index)
                    continue
                haystack = " ".join(str(row.get(c, "") or "") for c in search_columns).lower()
                if needle in haystack:
                    indices.append(index)
            total = len(indices)
            page_indices = indices[offset : offset + limit]
            list_columns = info["heavy_fields"] or info["fieldnames"]
            list_columns = [c for c in list_columns if c in info["fieldnames"]]
            rows_payload = []
            for index in page_indices:
                row = info["rows"][index]
                rows_payload.append(
                    {
                        "row_idx": index,
                        "primary": row.get(info["primary"], "") or "",
                        "preview": (row.get(info["preview"], "") or "") if info["preview"] else "",
                        "status": (row.get(info["status_col"], "") or "") if info["status_col"] else "",
                        "key": self._extra_key_of(info, row),
                        "fields": {c: (row.get(c, "") or "") for c in list_columns},
                    }
                )
            return {
                "ok": True,
                "id": info["id"],
                "label": info["label"],
                "total": total,
                "offset": offset,
                "limit": limit,
                "rows": rows_payload,
            }

    def extra_row(self, file_id: str, row_idx: int) -> dict:
        with self.lock:
            info = self._extra_info(file_id)
            rows = info["rows"]
            if not isinstance(row_idx, int) or not (0 <= row_idx < len(rows)):
                raise ValueError(f"Строка не найдена: {row_idx!r}")
            row = rows[row_idx]
            return {
                "ok": True,
                "id": info["id"],
                "label": info["label"],
                "file": info["file"],
                "row_idx": row_idx,
                "primary": row.get(info["primary"], "") or "",
                "preview": (row.get(info["preview"], "") or "") if info["preview"] else "",
                "status": (row.get(info["status_col"], "") or "") if info["status_col"] else "",
                "key": self._extra_key_of(info, row),
                "editable_fields": info["editable"],
                "fields": {c: (row.get(c, "") or "") for c in info["fieldnames"]},
            }

    def sync_catalog(self) -> dict:
        """Copy translation columns from category files into catalog.csv.

        Categories are the working source of truth (Studio writes there);
        catalog.csv is the master file merge_official_items.py regenerates
        categories from. Syncing before a merge run prevents that script
        from overwriting Studio translations with the stale catalog.
        Only ru_name/name_status/ru_lore/lore_status are copied by id;
        rows missing in catalog are appended whole (category rows share
        the catalog schema). A rolling .bak copy is kept next to catalog.
        """
        with self.lock:
            catalog_path = self.category_dir.parent / "catalog.csv"
            if not catalog_path.is_file():
                raise ValueError(f"catalog.csv не найден: {catalog_path}")
            raw_backup = catalog_path.read_bytes()
            cat_fields, cat_bom, cat_rows = self._read_csv(catalog_path)
            trans_cols = ["ru_name", "name_status", "ru_lore", "lore_status"]
            missing_cols = [c for c in trans_cols if c not in cat_fields]
            if missing_cols:
                raise ValueError(f"В catalog.csv нет колонок: {', '.join(missing_cols)}")
            by_id = {}
            for row in cat_rows:
                rid = (row.get("id", "") or "").strip()
                if rid and rid not in by_id:
                    by_id[rid] = row
            updated_rows = 0
            updated_cells = 0
            added_rows = 0
            for fname in sorted(self.item_files):
                info = self.item_files[fname]
                for row in info["rows"]:
                    rid = (row.get("id", "") or "").strip()
                    if not rid:
                        continue
                    target = by_id.get(rid)
                    if target is None:
                        new_row = {c: (row.get(c, "") or "") for c in cat_fields}
                        cat_rows.append(new_row)
                        by_id[rid] = new_row
                        added_rows += 1
                        continue
                    changed = False
                    for column in trans_cols:
                        value = row.get(column, "") or ""
                        if (target.get(column, "") or "") != value:
                            target[column] = value
                            updated_cells += 1
                            changed = True
                    if changed:
                        updated_rows += 1
            backup_path = catalog_path.with_name(catalog_path.name + ".bak")
            backup_path.write_bytes(raw_backup)
            self._write_csv_atomic(catalog_path, cat_fields, cat_rows, has_bom=cat_bom)
            return {
                "ok": True,
                "updated_rows": updated_rows,
                "updated_cells": updated_cells,
                "added_rows": added_rows,
                "backup_file": backup_path.name,
                "written_files": [catalog_path.name],
            }

    def set_unlink(self, scope: str, link_key: str, unlinked: bool) -> dict:
        with self.lock:
            target = self.unlinked_lores if scope == "lore" else self.unlinked_names
            if unlinked:
                target.add(link_key)
            else:
                target.discard(link_key)
            self._save_state()
            return {
                "ok": True,
                "unlinked_names": sorted(self.unlinked_names),
                "unlinked_lores": sorted(self.unlinked_lores),
            }

    # -- ability CRUD -------------------------------------------------
    # Abilities are identified by their (unique) EN name. Row indices shift
    # after add/delete, so mutations address rows by name, never by index.

    def _ability_rows(self) -> list[dict]:
        if not self.ability_file:
            raise ValueError("ability_names.csv is not loaded")
        return self.ability_file["rows"]

    @staticmethod
    def _find_ability(rows: list[dict], name_en: str) -> int:
        matches = [
            index
            for index, row in enumerate(rows)
            if (row.get("name_en", "") or "").strip() == name_en.strip()
        ]
        if not matches:
            raise ValueError(f"Способность не найдена: {name_en!r}")
        if len(matches) > 1:
            raise ValueError(f"Неоднозначное название, строк несколько: {name_en!r}")
        return matches[0]

    def _known_item_ids(self) -> set[str]:
        known: set[str] = set()
        for info in self.item_files.values():
            for row in info["rows"]:
                for key in ("id", "base_id"):
                    value = (row.get(key, "") or "").strip()
                    if value:
                        known.add(value)
                        known.add(value.split(";")[0])
        return known

    def rename_ability(
        self,
        old_name: object,
        new_name: object,
        propagate: bool = True,
        clear_ru: bool = False,
    ) -> dict:
        with self.lock:
            rows = self._ability_rows()
            old = str(old_name or "").strip()
            new = str(new_name or "").strip()
            if not old:
                raise ValueError("Требуется старое название способности (old_name_en)")
            if not new:
                raise ValueError("Новое название не может быть пустым")
            if "\n" in new or "\r" in new:
                raise ValueError("Название не может содержать переносы строк")
            index = self._find_ability(rows, old)
            actual_old = (rows[index].get("name_en", "") or "").strip()
            if new == actual_old:
                raise ValueError("Новое название совпадает со старым")
            new_lower = new.lower()
            for other_index, row in enumerate(rows):
                if other_index == index:
                    continue
                if (row.get("name_en", "") or "").strip().lower() == new_lower:
                    raise ValueError(f"Способность с таким названием уже есть: {new!r}")

            target = rows[index]
            target["name_en"] = new
            if clear_ru:
                target["ru_name"] = ""
            example_updated = False
            example = target.get("example_line", "") or ""
            replaced_example, example_changed = _replace_ability_refs(
                example, actual_old, new
            )
            if example_changed:
                target["example_line"] = replaced_example
                example_updated = True

            touched_item_files: set[str] = set()
            updated_lore_rows = 0
            if propagate:
                for fname, info in self.item_files.items():
                    changed = False
                    for row in info["rows"]:
                        lore = row.get("lore_en", "") or ""
                        if actual_old not in lore and _ability_core(actual_old) not in lore:
                            continue
                        replaced, did_change = _replace_ability_refs(
                            lore, actual_old, new
                        )
                        if did_change and replaced != lore:
                            row["lore_en"] = replaced
                            updated_lore_rows += 1
                            changed = True
                    if changed:
                        touched_item_files.add(fname)

            try:
                for fname in sorted(touched_item_files):
                    info = self.item_files[fname]
                    self._write_csv_atomic(
                        info["path"],
                        info["fieldnames"],
                        info["rows"],
                        has_bom=info["has_bom"],
                    )
                self._write_csv_atomic(
                    self.ability_file["path"],
                    self.ability_file["fieldnames"],
                    rows,
                    has_bom=self.ability_file["has_bom"],
                )
            except Exception:
                self.reload()
                raise

            return {
                "ok": True,
                "old_name_en": actual_old,
                "new_name_en": new,
                "row_idx": index,
                "updated_lore_rows": updated_lore_rows,
                "example_line_updated": example_updated,
                "written_files": sorted(touched_item_files)
                + [self.ability_file["file"]],
            }

    def add_ability(self, payload: dict) -> dict:
        with self.lock:
            rows = self._ability_rows()
            if not isinstance(payload, dict):
                raise ValueError("Тело запроса должно быть объектом")
            name_en = str(payload.get("name_en") or "").strip()
            if not name_en:
                raise ValueError("Требуется название способности (name_en)")
            if "\n" in name_en or "\r" in name_en:
                raise ValueError("Название не может содержать переносы строк")
            name_lower = name_en.lower()
            for row in rows:
                if (row.get("name_en", "") or "").strip().lower() == name_lower:
                    raise ValueError(f"Способность с таким названием уже есть: {name_en!r}")

            items = str(payload.get("items") or "").strip()
            count_value = payload.get("item_count")
            item_count = _derive_item_count(items)
            if isinstance(count_value, bool):
                raise ValueError("item_count должен быть числом")
            if count_value is not None and str(count_value).strip() != "":
                try:
                    parsed_count = int(count_value)
                except (TypeError, ValueError):
                    raise ValueError("item_count должен быть числом") from None
                if parsed_count < 0:
                    raise ValueError("item_count не может быть отрицательным")
                item_count = parsed_count

            example_line = str(payload.get("example_line") or "").strip() or name_en
            new_row = {field: "" for field in self.ability_file["fieldnames"]}
            values = {
                "name_en": name_en,
                "ru_name": str(payload.get("ru_name") or "").strip(),
                "items": items,
                "item_count": str(item_count),
                "example_line": example_line,
            }
            for column, value in values.items():
                if column in new_row:
                    new_row[column] = value

            lowers = [
                (row.get("name_en", "") or "").strip().lower() for row in rows
            ]
            if lowers == sorted(lowers):
                insert_at = bisect.bisect_left(lowers, name_lower)
            else:
                insert_at = len(rows)
            rows.insert(insert_at, new_row)
            try:
                self._write_csv_atomic(
                    self.ability_file["path"],
                    self.ability_file["fieldnames"],
                    rows,
                    has_bom=self.ability_file["has_bom"],
                )
            except Exception:
                self.reload()
                raise

            known_ids = self._known_item_ids()
            unknown_items = [
                item_id
                for item_id in _ability_item_ids(items)
                if item_id not in known_ids
            ]
            return {
                "ok": True,
                "name_en": name_en,
                "row_idx": insert_at,
                "item_count": item_count,
                "unknown_items": unknown_items,
                "total": len(rows),
            }

    def delete_ability(self, name_en: object) -> dict:
        with self.lock:
            rows = self._ability_rows()
            name = str(name_en or "").strip()
            if not name:
                raise ValueError("Требуется название способности (name_en)")
            index = self._find_ability(rows, name)
            actual_name = (rows[index].get("name_en", "") or "").strip()

            affected_rows = 0
            affected_files: set[str] = set()
            core = _ability_core(actual_name)
            for fname, info in self.item_files.items():
                for row in info["rows"]:
                    lore = row.get("lore_en", "") or ""
                    if actual_name in lore or (core and core in lore):
                        affected_rows += 1
                        affected_files.add(fname)
            del rows[index]
            try:
                self._write_csv_atomic(
                    self.ability_file["path"],
                    self.ability_file["fieldnames"],
                    rows,
                    has_bom=self.ability_file["has_bom"],
                )
            except Exception:
                self.reload()
                raise
            return {
                "ok": True,
                "deleted": actual_name,
                "row_idx_was": index,
                "affected_lore_rows": affected_rows,
                "affected_files": sorted(affected_files),
                "total": len(rows),
            }


class StudioHandler(BaseHTTPRequestHandler):
    store: StudioStore
    token: str
    html_bytes: bytes

    def _send(self, status: int, body: bytes, content_type: str) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            self.wfile.write(body)
        except BrokenPipeError:
            pass

    def _json(self, status: int, payload: dict) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self._send(status, body, "application/json; charset=utf-8")

    def _check_token(self) -> bool:
        if self.headers.get("X-Studio-Token") != self.token:
            self._json(403, {"ok": False, "error": "Invalid studio token"})
            return False
        return True

    def _read_json(self) -> dict:
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length) if length > 0 else b"{}"
        data = json.loads(raw.decode("utf-8"))
        if not isinstance(data, dict):
            raise ValueError("JSON body must be an object")
        return data

    def do_GET(self) -> None:
        path = urlparse(self.path).path
        if path in ("/", "/index.html"):
            page = HTML_PATH.read_text(encoding="utf-8").replace("__STUDIO_TOKEN__", self.token)
            self._send(200, page.encode("utf-8"), "text/html; charset=utf-8")
            return
        if path == "/api/bootstrap":
            self._json(200, self.store.bootstrap_payload())
            return
        if path in ("/api/extra", "/api/extra-row"):
            params = parse_qs(urlparse(self.path).query)
            file_id = (params.get("id") or [""])[0]
            try:
                if path == "/api/extra":
                    result = self.store.extra_query(
                        file_id,
                        query=(params.get("q") or [""])[0],
                        offset=int((params.get("offset") or ["0"])[0] or 0),
                        limit=int((params.get("limit") or ["100"])[0] or 100),
                    )
                else:
                    result = self.store.extra_row(
                        file_id, int((params.get("row_idx") or ["-1"])[0])
                    )
                self._json(200, result)
            except ValueError as exc:
                self._json(400, {"ok": False, "error": str(exc)})
            except Exception as exc:
                self._json(500, {"ok": False, "error": str(exc)})
            return
        self._send(404, b"Not found", "text/plain; charset=utf-8")

    def do_POST(self) -> None:
        path = urlparse(self.path).path
        if not self._check_token():
            return
        try:
            payload = self._read_json()
        except Exception as exc:
            self._json(400, {"ok": False, "error": str(exc)})
            return

        if path == "/api/save":
            updates = payload.get("updates", [])
            if not isinstance(updates, list):
                self._json(400, {"ok": False, "error": "updates must be a list"})
                return
            try:
                result = self.store.save_updates(updates)
                self._json(200, result)
            except Exception as exc:
                self._json(500, {"ok": False, "error": str(exc)})
            return

        if path == "/api/unlink":
            scope = payload.get("scope", "name")
            link_key = payload.get("link_key", "")
            unlinked = bool(payload.get("unlinked", True))
            if scope not in ("name", "lore"):
                self._json(400, {"ok": False, "error": "scope must be 'name' or 'lore'"})
                return
            if not isinstance(link_key, str) or not link_key:
                self._json(400, {"ok": False, "error": "link_key required"})
                return
            try:
                result = self.store.set_unlink(scope, link_key, unlinked)
                self._json(200, result)
            except Exception as exc:
                self._json(500, {"ok": False, "error": str(exc)})
            return

        if path == "/api/sync-catalog":
            try:
                result = self.store.sync_catalog()
                self._json(200, result)
            except ValueError as exc:
                self._json(400, {"ok": False, "error": str(exc)})
            except Exception as exc:
                self._json(500, {"ok": False, "error": str(exc)})
            return

        if path == "/api/reload":
            try:
                self.store.reload()
                self._json(200, self.store.bootstrap_payload())
            except Exception as exc:
                self._json(500, {"ok": False, "error": str(exc)})
            return

        if path in ("/api/ability/rename", "/api/ability/add", "/api/ability/delete"):
            try:
                if path == "/api/ability/rename":
                    result = self.store.rename_ability(
                        payload.get("old_name_en", ""),
                        payload.get("new_name_en", ""),
                        propagate=bool(
                            payload.get(
                                "propagate", payload.get("propagate_lore_en", True)
                            )
                        ),
                        clear_ru=bool(
                            payload.get("clear_ru", payload.get("clear_ru_name", False))
                        ),
                    )
                elif path == "/api/ability/add":
                    result = self.store.add_ability(payload)
                else:
                    result = self.store.delete_ability(payload.get("name_en", ""))
                self._json(200, result)
            except ValueError as exc:
                self._json(400, {"ok": False, "error": str(exc)})
            except Exception as exc:
                self._json(500, {"ok": False, "error": str(exc)})
            return

        self._json(404, {"ok": False, "error": "Not found"})

    def log_message(self, fmt: str, *args: object) -> None:
        sys.stdout.write("[studio] " + (fmt % args) + "\n")
        sys.stdout.flush()


def _probe_host(host: str) -> str:
    if host in ("0.0.0.0", "::", "[::]", ""):
        return "127.0.0.1"
    return host


def _is_studio_running(host: str, port: int) -> bool:
    """Return True when an existing SkyTranslate Studio answers on this port."""
    try:
        request = urllib.request.Request(
            f"http://{_probe_host(host)}:{port}/",
            headers={"User-Agent": "SkyTranslate Studio launcher"},
        )
        with urllib.request.urlopen(request, timeout=0.9) as response:
            if response.status != 200:
                return False
            head = response.read(65536).decode("utf-8", "ignore")
            return "SkyTranslate Studio" in head or "const STUDIO_TOKEN" in head
    except Exception:
        return False


def bind_studio_server(host: str, preferred_port: int) -> tuple[ThreadingHTTPServer | None, int | None, bool]:
    """Bind the first available port.

    Returns (server, actual_port, already_running). If an existing Studio
    answers on the preferred port, `server` is None and `already_running` is
    True.
    """
    if preferred_port == 0:
        candidates = [0]
    else:
        candidates = list(range(preferred_port, min(preferred_port + 10, 65536)))
    for candidate in candidates:
        try:
            server = ThreadingHTTPServer((host, candidate), StudioHandler)
            return server, int(server.server_address[1]), False
        except OSError as exc:
            if exc.errno not in (errno.EADDRINUSE, errno.EACCES):
                raise
            if _is_studio_running(host, candidate):
                return None, candidate, True
            if candidate != preferred_port:
                continue
            print(f"  Порт {candidate} занят, ищу свободный…", flush=True)
    return None, None, False


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=(
            "SkyTranslate Studio — локальный редактор CSV-переводов "
            "data/items_by_category/*.csv и ability_names.csv."
        )
    )
    parser.add_argument("--dir", default=str(DEFAULT_CATEGORY_DIR), help="Category CSV directory")
    parser.add_argument("--glossary", default=str(DEFAULT_GLOSSARY), help="Glossary CSV path")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument(
        "--port",
        type=int,
        default=8765,
        help="Preferred port; if it is busy, the next 10 ports are tried automatically",
    )
    parser.add_argument("--no-browser", action="store_true", help="Do not open browser automatically")
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    if not (0 <= args.port <= 65535):
        raise SystemExit("--port должен быть в диапазоне 0–65535")
    cat_dir = Path(args.dir).resolve()
    glossary_path = Path(args.glossary).resolve()
    if not cat_dir.is_dir():
        raise SystemExit(f"Category directory not found: {cat_dir}")
    if not HTML_PATH.is_file():
        raise SystemExit(f"UI template not found: {HTML_PATH}")

    StudioHandler.token = secrets.token_urlsafe(24)
    server, chosen_port, already_running = bind_studio_server(args.host, args.port)
    display_host = _probe_host(args.host)
    url = f"http://{display_host}:{chosen_port}/"

    if already_running:
        print(f"SkyTranslate Studio уже запущен: {url}")
        print("Откройте этот адрес. Чтобы запустить второй экземпляр, укажите другой --port.")
        if not args.no_browser:
            try:
                webbrowser.open(url)
            except Exception:
                pass
        return

    if server is None:
        raise SystemExit(
            "Не удалось найти свободный порт (проверены "
            f"{args.port}–{min(args.port + 9, 65535)}). "
            "Укажите свободный порт вручную, например: --port 8888"
        )

    if args.port != 0 and chosen_port != args.port:
        print(f"Порт {args.port} занят — использую {chosen_port}.")

    try:
        StudioHandler.store = StudioStore(cat_dir, glossary_path)
    except Exception:
        server.server_close()
        raise
    server.daemon_threads = True
    print(f"SkyTranslate Studio: {url}")
    print(
        f"Data dir: {cat_dir} "
        f"({len(StudioHandler.store.item_files)} category files)"
    )
    print("Ctrl+C to stop.")
    if not args.no_browser:
        try:
            webbrowser.open(url)
        except Exception:
            pass
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nStopping SkyTranslate Studio.")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
