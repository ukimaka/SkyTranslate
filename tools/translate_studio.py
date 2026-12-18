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
import datetime as dt
import errno
import hashlib
import io
import json
import os
import re
import secrets
import shutil
import subprocess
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


# ============================================================================
# GitHub sync: 3-way CSV merge + git/GitHub adapters for Studio
# ============================================================================
#
# Модель данных:
#   base   — состояние базы на момент последней синхронизации с GitHub
#            (снимок в data/.studio_sync/base; при первом запуске — дерево
#            data-репозитория на merge-base локальной ветки и origin/branch);
#   local  — текущие файлы Studio (data/items_by_category/*.csv, glossary);
#   remote — файлы из актуальной ветки GitHub (git fetch перед каждым push).
#
# Правила слияния (на уровне ячейки, ключ строки определяется по файлу):
#   * local == remote                  -> без изменений;
#   * local == base (пользователь не менял) -> берётся remote;
#   * remote == base (на GitHub не меняли)  -> сохраняется local;
#   * изменили оба, значения разные:
#       - поле — перевод (ru_name, ru_lore, russian, alt_russian, term_ru)
#         и remote-значение непустое -> приоритет у GitHub (перевод уже есть);
#       - иначе -> сохраняется локальная правка пользователя.
#   Строки:
#     * добавленная локально -> добавляется (в конец файла);
#     * добавленная на GitHub -> сохраняется;
#     * удалённая на GitHub, локально не менялась -> удаляется;
#     * удалённая на GitHub, но локально изменена -> локальная версия сохраняется;
#     * удалённая локально, на GitHub не менялась -> удаляется;
#     * удалённая локально, но на GitHub изменена -> сохраняется, если на GitHub
#       появился непустой перевод; иначе удаление принимается.
#   Порядок строк: сначала порядок GitHub, затем локальные добавления.
#   Файлы: добавленные/удалённые файлы обрабатываются по тем же правилам
#   (удаление файла на GitHub при локальных правках сохраняет локальную версию).
# ============================================================================

DEFAULT_DATA_REPO = ROOT_DIR.parent / "SkyTranslate-data"
DEFAULT_DATA_REPO_SLUG = "ukimaka/SkyTranslate-data"
DEFAULT_CODE_REPO_SLUG = "ukimaka/SkyTranslate"
MANAGED_ITEM_DIR = "items_by_category"
MANAGED_GLOSSARY = "glossary_draft.csv"
TRANSLATION_FIELDS = frozenset({"ru_name", "ru_lore", "russian", "alt_russian", "term_ru"})
STUDIO_PR_FILES = [
    "tools/translate_studio.py",
    "tools/translate_studio.html",
    "tools/test_translate_studio_git.py",
]
MAX_MERGE_CONFLICTS = 200
TOKEN_MISSING_MSG = (
    "Токен GitHub не найден. Укажите его в ~/.config/skytranslate/github_token "
    "или в переменной GITHUB_TOKEN (для приватных репозиториев нужны права "
    "Contents: Read and write и Pull requests: Read and write)."
)
GIT_ASKPASS_HELPER = """#!/bin/sh
case "$1" in
  *Username*|*username*) printf '%s\\n' 'x-access-token' ;;
  *Password*|*password*) printf '%s' "$SKYTRANSLATE_GIT_TOKEN" ;;
  *) printf '\\n' ;;
esac
"""


class GitHubError(RuntimeError):
    """Ошибка push/PR с машинным кодом и HTTP-статусом для Studio API."""

    def __init__(self, message: str, *, code: str = "github_error", http_status: int = 500, details: dict | None = None):
        super().__init__(message)
        self.code = code
        self.http_status = http_status
        self.details = dict(details or {})


class GitRun:
    """Результат запуска git-команды (bytes, чтобы не портить BOM/UTF-8)."""

    def __init__(self, returncode: int, stdout: bytes | str = b"", stderr: bytes | str = b""):
        self.returncode = int(returncode)
        self.stdout = stdout if isinstance(stdout, bytes) else str(stdout).encode("utf-8")
        self.stderr = stderr if isinstance(stderr, bytes) else str(stderr).encode("utf-8")

    @property
    def out(self) -> str:
        return self.stdout.decode("utf-8", "replace")

    @property
    def err(self) -> str:
        return self.stderr.decode("utf-8", "replace")


def _default_git_runner(cmd, cwd=None, env=None, input_bytes=None) -> GitRun:
    proc = subprocess.run(
        cmd,
        cwd=cwd,
        env=env,
        input=input_bytes,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    return GitRun(proc.returncode, proc.stdout, proc.stderr)


def _default_api_request(method: str, url: str, token: str, data: bytes | None = None):
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", f"Bearer {token}")
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("User-Agent", "SkyTranslate-Studio/1.0")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            body = resp.read()
            return resp.status, (json.loads(body.decode("utf-8")) if body else None)
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", "replace")
        try:
            parsed = json.loads(body)
        except Exception:
            parsed = {"message": body}
        return exc.code, parsed


def _is_http_url(url: str) -> bool:
    return str(url or "").lower().startswith(("http://", "https://"))


def _write_bytes_atomic(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=path.name + ".", suffix=".tmp", dir=str(path.parent))
    os.close(fd)
    try:
        with open(tmp_name, "wb") as fh:
            fh.write(data)
        os.replace(tmp_name, path)
    finally:
        if os.path.exists(tmp_name):
            try:
                os.unlink(tmp_name)
            except OSError:
                pass


# ---------------------------------------------------------------------------
# CSV 3-way merge
# ---------------------------------------------------------------------------


def _parse_csv_bytes(raw: bytes | None) -> dict | None:
    """Parse CSV bytes into {fieldnames, has_bom, rows}; None means absent file."""
    if raw is None:
        return None
    has_bom = raw.startswith(b"\xef\xbb\xbf")
    try:
        text = raw.decode("utf-8-sig")
    except UnicodeDecodeError:
        text = raw.decode("utf-8", "replace")
    reader = csv.DictReader(io.StringIO(text, newline=""))
    fieldnames = [name for name in (reader.fieldnames or []) if name is not None]
    rows: list[dict[str, str]] = []
    for row in reader:
        rows.append({k: ("" if v is None else str(v)) for k, v in row.items() if k is not None})
    return {"fieldnames": fieldnames, "has_bom": has_bom, "rows": rows}


def _serialize_csv_bytes(fieldnames: list[str], rows: list[dict[str, str]], has_bom: bool = False) -> bytes:
    buf = io.StringIO(newline="")
    writer = csv.DictWriter(
        buf,
        fieldnames=fieldnames,
        lineterminator="\r\n",
        quoting=csv.QUOTE_MINIMAL,
        extrasaction="ignore",
    )
    writer.writeheader()
    for row in rows:
        writer.writerow({k: (row.get(k, "") or "") for k in fieldnames})
    data = buf.getvalue().encode("utf-8")
    return (b"\xef\xbb\xbf" + data) if has_bom else data


def _csv_content_equal(a: dict | None, b: dict | None) -> bool:
    if a is None or b is None:
        return a is None and b is None
    return a["fieldnames"] == b["fieldnames"] and a["rows"] == b["rows"]


def _is_managed_path(rel: str) -> bool:
    """Studio manages items_by_category/*.csv and glossary_draft.csv only."""
    rel = str(rel or "")
    if rel == MANAGED_GLOSSARY:
        return True
    prefix = MANAGED_ITEM_DIR + "/"
    if not rel.startswith(prefix):
        return False
    rest = rel[len(prefix):]
    return bool(rest) and "/" not in rest and rest.endswith(".csv") and not rest.startswith(".")


def _csv_key_columns(rel_path: str, fieldnames: list[str]) -> list[str]:
    cols = set(fieldnames or [])
    name = Path(rel_path).name
    if name == "ability_names.csv" and "name_en" in cols:
        return ["name_en"]
    if name == "SkyBlock_stats.csv" and {"category", "english"} <= cols:
        return ["category", "english"]
    if name == "glossary_draft.csv" and "term_en" in cols:
        return ["term_en"]
    if "id" in cols:
        return ["id"]
    if "name_en" in cols:
        return ["name_en"]
    if "term_en" in cols:
        return ["term_en"]
    if "english" in cols:
        return ["english"]
    return [fieldnames[0]] if fieldnames else []


def _index_csv_rows(rel_path: str, fieldnames: list[str], rows: list[dict[str, str]]):
    key_cols = _csv_key_columns(rel_path, fieldnames)
    counts: dict[tuple, int] = {}
    entries: list[tuple[tuple, str, dict[str, str]]] = []
    for row in rows:
        raw_key = tuple((row.get(c, "") or "") for c in key_cols)
        n = counts.get(raw_key, 0) + 1
        counts[raw_key] = n
        key = raw_key if n == 1 else raw_key + (f"#{n}",)
        label = " / ".join(v for v in raw_key if v) or "(без ключа)"
        if n > 1:
            label = f"{label} #{n}"
        entries.append((key, label, row))
    return key_cols, entries


def _row_equal(a: dict | None, b: dict | None) -> bool:
    if a is None or b is None:
        return a is None and b is None
    for key in set(a) | set(b):
        if (a.get(key, "") or "") != (b.get(key, "") or ""):
            return False
    return True


def _remote_new_translation(base_row: dict | None, remote_row: dict, fields: list[str]) -> str | None:
    """Поле-перевод, которое на GitHub стало непустым/изменилось относительно base."""
    base_row = base_row or {}
    for field in fields:
        if field not in TRANSLATION_FIELDS:
            continue
        remote_value = (remote_row.get(field, "") or "").strip()
        base_value = (base_row.get(field, "") or "")
        if remote_value and remote_value != base_value:
            return field
    return None


def _rows_map(rel_path: str, fieldnames: list[str], rows: list[dict[str, str]]) -> dict[tuple, tuple[str, dict[str, str]]]:
    _, entries = _index_csv_rows(rel_path, fieldnames, rows)
    return {key: (label, row) for key, label, row in entries}


def _count_changed_cells(rel_path: str, old: dict | None, new: dict | None) -> int:
    """Число изменённых ячеек между двумя версиями файла (для сводки UI)."""
    if old is None or new is None:
        return 0
    fields = list(old["fieldnames"])
    for field in new["fieldnames"]:
        if field not in fields:
            fields.append(field)
    old_map = _rows_map(rel_path, fields, old["rows"])
    new_map = _rows_map(rel_path, fields, new["rows"])
    count = 0
    for key, (_, new_row) in new_map.items():
        old_row = old_map.get(key, (None, {}))[1]
        for field in fields:
            if (old_row.get(field, "") or "") != (new_row.get(field, "") or ""):
                count += 1
    return count


def _annotate_side_rows(report: dict, rel_path: str, base: dict | None, changed: dict | None, side: str) -> None:
    """Заполняет rows.added_*/deleted_* для простого случая (изменилась только одна сторона)."""
    if changed is None:
        if base is not None:
            report["rows"][f"deleted_{side}"].append("(весь файл)")
        return
    if base is None:
        report["rows"][f"added_{side}"].append("(весь файл)")
        return
    fields = list(base["fieldnames"])
    for field in changed["fieldnames"]:
        if field not in fields:
            fields.append(field)
    base_map = _rows_map(rel_path, fields, base["rows"])
    changed_map = _rows_map(rel_path, fields, changed["rows"])
    for key, (label, _row) in changed_map.items():
        if key not in base_map:
            report["rows"][f"added_{side}"].append(label)
    for key, (label, _row) in base_map.items():
        if key not in changed_map:
            report["rows"][f"deleted_{side}"].append(label)


def _merge_csv_rows(
    rel_path: str,
    base: dict | None,
    local: dict,
    remote: dict,
    report: dict,
    conflict_limit: int = MAX_MERGE_CONFLICTS,
) -> tuple[list[str], list[dict[str, str]], str]:
    """Row/cell 3-way merge for present files. Returns (fieldnames, rows, status)."""
    fields: list[str] = []
    for parsed in (remote, local, base):
        if parsed:
            for field in parsed["fieldnames"]:
                if field not in fields:
                    fields.append(field)

    _, base_entries = _index_csv_rows(rel_path, fields, base["rows"] if base else [])
    _, local_entries = _index_csv_rows(rel_path, fields, local["rows"])
    _, remote_entries = _index_csv_rows(rel_path, fields, remote["rows"])
    base_map = {key: (label, row) for key, label, row in base_entries}
    local_map = {key: (label, row) for key, label, row in local_entries}
    remote_map = {key: (label, row) for key, label, row in remote_entries}

    def record_conflict(label: str, field: str, base_value: str, local_value: str, remote_value: str, resolution: str, reason: str) -> None:
        key = "conflicts_local" if resolution == "local" else "conflicts_remote"
        report["cells"][key] += 1
        if len(report["conflicts"]) < conflict_limit:
            report["conflicts"].append(
                {
                    "row": label,
                    "field": field,
                    "base": base_value,
                    "local": local_value,
                    "remote": remote_value,
                    "resolution": resolution,
                    "reason": reason,
                }
            )
        else:
            report["conflicts_truncated"] = True

    def merge_row(label: str, base_row: dict | None, local_row: dict, remote_row: dict) -> dict[str, str]:
        out: dict[str, str] = {}
        base_source = base_row or {}
        for field in fields:
            base_value = base_source.get(field, "") or ""
            local_value = local_row.get(field, "") or ""
            remote_value = remote_row.get(field, "") or ""
            if local_value == remote_value:
                out[field] = local_value
            elif local_value == base_value:
                out[field] = remote_value
                if remote_value != base_value:
                    report["cells"]["remote_applied"] += 1
            elif remote_value == base_value:
                out[field] = local_value
                if local_value != base_value:
                    report["cells"]["local_applied"] += 1
            elif field in TRANSLATION_FIELDS and remote_value.strip():
                out[field] = remote_value
                record_conflict(label, field, base_value, local_value, remote_value, "remote", "remote_translation_priority")
            else:
                out[field] = local_value
                record_conflict(label, field, base_value, local_value, remote_value, "local", "local_edit_preserved")
        return out

    result_rows: list[dict[str, str]] = []
    rows_report = report["rows"]

    # 1) Строки в порядке GitHub.
    for key, label, remote_row in remote_entries:
        if key in local_map:
            _, local_row = local_map[key]
            if key in base_map:
                _, base_row = base_map[key]
                result_rows.append(merge_row(label, base_row, local_row, remote_row))
            else:
                result_rows.append(merge_row(label, None, local_row, remote_row))
                rows_report["merged_both_added"].append(label)
            continue
        if key not in base_map:
            # Строка добавлена только на GitHub.
            result_rows.append({field: (remote_row.get(field, "") or "") for field in fields})
            rows_report["added_remote"].append(label)
            continue
        _, base_row = base_map[key]
        if _row_equal(remote_row, base_row):
            # Локально удалена, на GitHub не менялась -> принимаем удаление.
            rows_report["deleted_local"].append(label)
        else:
            changed_field = _remote_new_translation(base_row, remote_row, fields)
            if changed_field:
                # На GitHub появился перевод — не теряем его.
                result_rows.append({field: (remote_row.get(field, "") or "") for field in fields})
                rows_report["kept_remote_on_local_delete"].append(label)
                record_conflict(
                    label,
                    changed_field,
                    (base_row.get(changed_field, "") or ""),
                    "",
                    (remote_row.get(changed_field, "") or ""),
                    "remote",
                    "remote_translation_priority_on_local_delete",
                )
            else:
                rows_report["deleted_local"].append(label)
                report["notes"].append(
                    f"Строка «{label}» удалена локально, а на GitHub изменена без нового перевода — принято удаление"
                )

    # 2) Локальные строки, отсутствующие на GitHub (в порядке локального файла).
    for key, label, local_row in local_entries:
        if key in remote_map:
            continue
        if key in base_map:
            _, base_row = base_map[key]
            if _row_equal(local_row, base_row):
                rows_report["deleted_remote"].append(label)
            else:
                result_rows.append({field: (local_row.get(field, "") or "") for field in fields})
                rows_report["kept_local_on_remote_delete"].append(label)
                report["notes"].append(
                    f"Строка «{label}» удалена на GitHub, но локально изменена — сохранена локальная версия"
                )
        else:
            result_rows.append({field: (local_row.get(field, "") or "") for field in fields})
            rows_report["added_local"].append(label)

    return fields, result_rows, "merged"


def merge_csv_file(
    rel_path: str,
    base: dict | None,
    local: dict | None,
    remote: dict | None,
    *,
    conflict_limit: int = MAX_MERGE_CONFLICTS,
) -> dict:
    """Merge one managed CSV file. Returns {report, result(bytes|None), parsed}."""
    report: dict = {
        "path": rel_path,
        "status": "unchanged",
        "local_changed": not _csv_content_equal(local, base),
        "remote_changed": not _csv_content_equal(remote, base),
        "changed_from_remote": False,
        "rows": {
            "added_local": [],
            "added_remote": [],
            "deleted_local": [],
            "deleted_remote": [],
            "kept_local_on_remote_delete": [],
            "kept_remote_on_local_delete": [],
            "merged_both_added": [],
        },
        "cells": {"local_applied": 0, "remote_applied": 0, "conflicts_local": 0, "conflicts_remote": 0},
        "conflicts": [],
        "conflicts_truncated": False,
        "notes": [],
    }

    def finish(result_bytes: bytes | None, result_parsed: dict | None, status: str) -> dict:
        report["status"] = status
        report["changed_from_remote"] = not _csv_content_equal(result_parsed, remote)
        return {"report": report, "result": result_bytes, "parsed": result_parsed}

    # --- файл отсутствует с обеих сторон -----------------------------------
    if local is None and remote is None:
        return finish(None, None, "unchanged")

    # --- файл отсутствует локально -----------------------------------------
    if local is None:
        if base is None:
            # Файл добавлен на GitHub -> синхронизируем локально.
            return finish(_serialize_csv_bytes(remote["fieldnames"], remote["rows"], remote["has_bom"]), remote, "added_remote")
        if _csv_content_equal(remote, base):
            # Локальное удаление файла; на GitHub файл не менялся.
            _annotate_side_rows(report, rel_path, base, None, "local")
            return finish(None, None, "deleted_local")
        report["notes"].append(
            "Локальный файл отсутствует, но на GitHub он изменён — оставлена версия GitHub (локальное удаление файла не применено)"
        )
        report["rows"]["kept_remote_on_local_delete"].append("(весь файл)")
        return finish(_serialize_csv_bytes(remote["fieldnames"], remote["rows"], remote["has_bom"]), remote, "remote_kept_local_delete")

    # --- файл отсутствует на GitHub ----------------------------------------
    if remote is None:
        if base is None:
            return finish(_serialize_csv_bytes(local["fieldnames"], local["rows"], local["has_bom"]), local, "added_local")
        if _csv_content_equal(local, base):
            # Файл удалён на GitHub, локально не менялся -> принимаем удаление.
            _annotate_side_rows(report, rel_path, base, None, "remote")
            return finish(None, None, "deleted_remote")
        report["notes"].append(
            "Файл удалён на GitHub, но локально изменён — сохранена локальная версия (удаление файла не применено)"
        )
        report["rows"]["kept_local_on_remote_delete"].append("(весь файл)")
        return finish(_serialize_csv_bytes(local["fieldnames"], local["rows"], local["has_bom"]), local, "local_kept_remote_delete")

    # --- оба файла на месте -------------------------------------------------
    if _csv_content_equal(local, remote):
        return finish(_serialize_csv_bytes(remote["fieldnames"], remote["rows"], remote["has_bom"]), remote, "unchanged")
    if base is not None and _csv_content_equal(local, base):
        _annotate_side_rows(report, rel_path, base, remote, "remote")
        report["cells"]["remote_applied"] = _count_changed_cells(rel_path, base, remote)
        return finish(_serialize_csv_bytes(remote["fieldnames"], remote["rows"], remote["has_bom"]), remote, "remote")
    if base is not None and _csv_content_equal(remote, base):
        _annotate_side_rows(report, rel_path, base, local, "local")
        report["cells"]["local_applied"] = _count_changed_cells(rel_path, base, local)
        return finish(_serialize_csv_bytes(local["fieldnames"], local["rows"], local["has_bom"]), local, "local")

    fields, rows, status = _merge_csv_rows(rel_path, base, local, remote, report, conflict_limit=conflict_limit)
    result_parsed = {
        "fieldnames": fields,
        "rows": rows,
        "has_bom": remote["has_bom"] if remote is not None else local["has_bom"],
    }

    # Если результат совпадает с одной из сторон — сохраняем её исходные байты
    # (не создаём лишний diff из-за форматирования/BOM).
    if _csv_content_equal(result_parsed, remote):
        return finish(_serialize_csv_bytes(remote["fieldnames"], remote["rows"], remote["has_bom"]), remote, "unchanged")
    if _csv_content_equal(result_parsed, local):
        return finish(_serialize_csv_bytes(local["fieldnames"], local["rows"], local["has_bom"]), local, "local")
    return finish(_serialize_csv_bytes(fields, rows, result_parsed["has_bom"]), result_parsed, status)


def _aggregate_merge_reports(paths: list[str], results: dict[str, dict]) -> dict:
    """Build public, JSON-friendly summary from per-file merge results."""
    file_reports: list[dict] = []
    conflicts: list[dict] = []
    conflicts_truncated = False
    rows_agg = {
        "added_local": [],
        "added_remote": [],
        "deleted_local": [],
        "deleted_remote": [],
        "kept_local_on_remote_delete": [],
        "kept_remote_on_local_delete": [],
        "merged_both_added": [],
    }
    cells_agg = {"local_applied": 0, "remote_applied": 0, "conflicts_local": 0, "conflicts_remote": 0}
    warnings: list[str] = []
    files_to_push: list[str] = []
    remote_changed_files: list[str] = []
    local_changed_files: list[str] = []
    result: dict[str, bytes] = {}
    result_parsed: dict[str, dict] = {}
    for rel in paths:
        item = results[rel]
        rep = item["report"]
        if item["result"] is not None:
            result[rel] = item["result"]
            if item["parsed"] is not None:
                result_parsed[rel] = item["parsed"]
        if rep["changed_from_remote"]:
            files_to_push.append(rel)
        if rep["remote_changed"]:
            remote_changed_files.append(rel)
        if rep["local_changed"]:
            local_changed_files.append(rel)
        for key, value in rep["cells"].items():
            cells_agg[key] += value
        for key in rows_agg:
            for label in rep["rows"].get(key, []):
                rows_agg[key].append({"file": rel, "row": label})
        for conflict in rep["conflicts"]:
            if len(conflicts) < MAX_MERGE_CONFLICTS:
                entry = dict(conflict)
                entry["file"] = rel
                conflicts.append(entry)
            else:
                conflicts_truncated = True
        if rep.get("conflicts_truncated"):
            conflicts_truncated = True
        for note in rep.get("notes", []):
            warnings.append(f"{rel}: {note}")
        if rep["status"] != "unchanged" or rep["local_changed"] or rep["remote_changed"]:
            file_reports.append(
                {
                    "path": rel,
                    "status": rep["status"],
                    "local_changed": rep["local_changed"],
                    "remote_changed": rep["remote_changed"],
                    "changed_from_remote": rep["changed_from_remote"],
                    "rows": {k: len(v) for k, v in rep["rows"].items()},
                    "cells": dict(rep["cells"]),
                }
            )
    counts = {key: len(value) for key, value in rows_agg.items()}
    summary = {
        "files_total": len(paths),
        "files_changed_from_remote": len(files_to_push),
        "remote_changed_files": len(remote_changed_files),
        "local_changed_files": len(local_changed_files),
        "rows_added_local": counts["added_local"],
        "rows_added_remote": counts["added_remote"],
        "rows_deleted_local": counts["deleted_local"],
        "rows_deleted_remote": counts["deleted_remote"],
        "rows_kept_local_on_remote_delete": counts["kept_local_on_remote_delete"],
        "rows_kept_remote_on_local_delete": counts["kept_remote_on_local_delete"],
        "rows_merged_both_added": counts["merged_both_added"],
        "cells_local_applied": cells_agg["local_applied"],
        "cells_remote_applied": cells_agg["remote_applied"],
        "conflicts_saved_local": cells_agg["conflicts_local"],
        "conflicts_taken_remote": cells_agg["conflicts_remote"],
    }
    return {
        "result": result,
        "result_parsed": result_parsed,
        "files": file_reports,
        "files_to_push": files_to_push,
        "remote_changed_files": remote_changed_files,
        "local_changed_files": local_changed_files,
        "needs_merge": bool(remote_changed_files),
        "remote_changed": bool(remote_changed_files),
        "local_changed": bool(local_changed_files),
        "has_changes": bool(files_to_push),
        "cells": cells_agg,
        "rows": rows_agg,
        "conflicts": conflicts,
        "conflicts_truncated": conflicts_truncated,
        "warnings": warnings,
        "summary": summary,
    }


def merge_managed_files(
    base_files: dict[str, bytes],
    local_files: dict[str, bytes],
    remote_files: dict[str, bytes],
) -> dict:
    """Merge every managed file (base/local/remote maps: rel -> raw bytes, absent key = no file)."""
    paths = sorted(set(base_files) | set(local_files) | set(remote_files))
    results: dict[str, dict] = {}
    for rel in paths:
        base_parsed = _parse_csv_bytes(base_files[rel]) if rel in base_files else None
        local_parsed = _parse_csv_bytes(local_files[rel]) if rel in local_files else None
        remote_parsed = _parse_csv_bytes(remote_files[rel]) if rel in remote_files else None
        results[rel] = merge_csv_file(rel, base_parsed, local_parsed, remote_parsed)
    return _aggregate_merge_reports(paths, results)


def public_merge_report(merged: dict, *, max_rows: int = 25, max_conflicts: int = MAX_MERGE_CONFLICTS) -> dict:
    """Trim merge result for HTTP response/dialog (full details remain in backup report.json)."""
    def trim(items: list, limit: int = max_rows):
        return {"items": list(items)[:limit], "total": len(items), "truncated": len(items) > limit}

    return {
        "files": merged["files"],
        "files_to_push": merged["files_to_push"],
        "remote_changed_files": merged["remote_changed_files"],
        "local_changed_files": merged["local_changed_files"],
        "summary": merged["summary"],
        "warnings": merged["warnings"][:30],
        "warnings_total": len(merged["warnings"]),
        "conflicts": merged["conflicts"][:max_conflicts],
        "conflicts_truncated": merged["conflicts_truncated"],
        "rows": {
            "added_local": trim(merged["rows"]["added_local"]),
            "added_remote": trim(merged["rows"]["added_remote"]),
            "deleted_local": trim(merged["rows"]["deleted_local"]),
            "deleted_remote": trim(merged["rows"]["deleted_remote"]),
            "kept_local_on_remote_delete": trim(merged["rows"]["kept_local_on_remote_delete"]),
            "kept_remote_on_local_delete": trim(merged["rows"]["kept_remote_on_local_delete"]),
            "merged_both_added": trim(merged["rows"]["merged_both_added"]),
        },
    }


class GitHubSync:
    """Git/GitHub adapter around the 3-way merge.

    `runner` and `api_func` are injectable for tests; by default real git is
    used for local operations (and fetch/push), and GitHub REST API for PRs.
    """

    def __init__(
        self,
        *,
        category_dir: Path,
        glossary_path: Path,
        data_repo: Path | None = None,
        repo: str = DEFAULT_DATA_REPO_SLUG,
        branch: str = "main",
        token: str = "",
        code_repo_dir: Path | None = None,
        code_repo: str = DEFAULT_CODE_REPO_SLUG,
        code_branch: str = "main",
        pr_branch_prefix: str = "studio/",
        state_dir: Path | None = None,
        backup_dir: Path | None = None,
        data_remote_url: str | None = None,
        code_remote_url: str | None = None,
        git_askpass: str | None = None,
        api_func=None,
        api_base: str = "https://api.github.com",
        git_bin: str = "git",
        runner=None,
        now_func=None,
        studio_files: list[str] | None = None,
    ) -> None:
        self.category_dir = Path(category_dir).resolve()
        self.glossary_path = Path(glossary_path).resolve()
        self.data_root = self.category_dir.parent
        self.data_repo = Path(data_repo).resolve() if data_repo else None
        self.repo = str(repo or DEFAULT_DATA_REPO_SLUG).strip()
        self.branch = str(branch or "main").strip()
        self.token = str(token or "").strip()
        self.code_repo_dir = Path(code_repo_dir).resolve() if code_repo_dir else ROOT_DIR
        self.code_repo = str(code_repo or DEFAULT_CODE_REPO_SLUG).strip()
        self.code_branch = str(code_branch or "main").strip()
        self.pr_branch_prefix = str(pr_branch_prefix or "studio/").strip()
        self.state_dir = Path(state_dir).resolve() if state_dir else self.data_root / ".studio_sync"
        self.backup_dir = Path(backup_dir).resolve() if backup_dir else self.data_root / "backups"
        self.data_remote_url = data_remote_url
        self.code_remote_url = code_remote_url
        self.git_askpass = git_askpass
        self.api_func = api_func
        self.api_base = str(api_base or "https://api.github.com").rstrip("/")
        self.git_bin = git_bin
        self.runner = runner or _default_git_runner
        self.now_func = now_func or (lambda: dt.datetime.now(dt.timezone.utc))
        self.studio_files = list(studio_files or STUDIO_PR_FILES)
        self.git_user_name = "SkyTranslate Studio"
        self.git_user_email = "studio@skytranslate.local"

    # -- basics ---------------------------------------------------------
    def _now(self):
        return self.now_func()

    def _stamp(self) -> str:
        return self._now().strftime("%Y%m%d-%H%M%S")

    def _iso_now(self) -> str:
        return self._now().replace(microsecond=0).isoformat().replace("+00:00", "Z")

    def _clean(self, text: object, limit: int = 1500) -> str:
        value = str(text or "")
        if self.token:
            value = value.replace(self.token, "***")
        value = re.sub(r"(gh[pousr]_[A-Za-z0-9_]{10,}|github_pat_[A-Za-z0-9_]{10,})", "***", value)
        value = value.strip()
        if len(value) > limit:
            value = value[:limit] + "…"
        return value

    def _run(self, args: list[str], *, cwd: Path | str | None = None, env: dict | None = None, check: bool = True) -> GitRun:
        cmd = [self.git_bin] + [str(a) for a in args]
        try:
            result = self.runner(cmd, cwd=str(cwd) if cwd else None, env=env, input_bytes=None)
        except FileNotFoundError:
            raise GitHubError("git не найден в PATH — установите git для работы кнопок GitHub", code="git_missing", http_status=500) from None
        except Exception as exc:
            raise GitHubError(f"Не удалось запустить git: {self._clean(exc)}", code="git_error", http_status=500) from None
        if not isinstance(result, GitRun):
            stdout = getattr(result, "stdout", b"")
            stderr = getattr(result, "stderr", b"")
            result = GitRun(getattr(result, "returncode", 1), stdout, stderr)
        if check and result.returncode != 0:
            detail = self._clean(result.err or result.out or f"код {result.returncode}")
            raise GitHubError(f"git {args[0]} завершился с ошибкой: {detail}", code="git_error", http_status=502)
        return result

    def _ensure_askpass_helper(self) -> str:
        path = Path(tempfile.gettempdir()) / f"skytranslate-askpass-{os.getpid()}.sh"
        try:
            current = path.read_text(encoding="utf-8") if path.is_file() else ""
            if current != GIT_ASKPASS_HELPER:
                path.write_text(GIT_ASKPASS_HELPER, encoding="utf-8")
                os.chmod(path, 0o700)
        except OSError:
            return ""
        return str(path)

    def _askpass_file(self) -> Path:
        if self.git_askpass:
            return Path(self.git_askpass).expanduser()
        return Path.home() / ".config" / "skytranslate" / "git-askpass.sh"

    def _git_env(self) -> dict:
        env = os.environ.copy()
        env["GIT_TERMINAL_PROMPT"] = "0"
        if self.token:
            helper = self._ensure_askpass_helper()
            if helper:
                env["GIT_ASKPASS"] = helper
                env["SKYTRANSLATE_GIT_TOKEN"] = self.token
        else:
            askpass = self._askpass_file()
            if askpass.is_file():
                env["GIT_ASKPASS"] = str(askpass)
        return env

    def _require_push_auth(self, remote_url: str) -> None:
        if _is_http_url(remote_url) and not self.token and not self._askpass_file().is_file():
            raise GitHubError(TOKEN_MISSING_MSG, code="token_missing", http_status=401)

    def _require_token(self) -> None:
        if not self.token:
            raise GitHubError(TOKEN_MISSING_MSG, code="token_missing", http_status=401)

    def _api(self, method: str, url: str, payload: dict | None = None):
        if not self.token:
            raise GitHubError(TOKEN_MISSING_MSG, code="token_missing", http_status=401)
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8") if payload is not None else None
        func = self.api_func or _default_api_request
        try:
            result = func(method, url, self.token, body)
        except Exception as exc:
            raise GitHubError("Не удалось обратиться к GitHub API: " + self._clean(exc), code="api_error", http_status=502) from None
        if isinstance(result, tuple) and len(result) == 2:
            return result[0], result[1]
        raise GitHubError("GitHub API вернул неожиданный ответ", code="api_error", http_status=502)

    # -- paths / files ---------------------------------------------------
    def _managed_local_sources(self) -> dict[str, Path]:
        sources: dict[str, Path] = {}
        if self.category_dir.is_dir():
            for path in sorted(self.category_dir.glob("*.csv")):
                if path.is_file():
                    sources[f"{MANAGED_ITEM_DIR}/{path.name}"] = path
        if self.glossary_path.is_file():
            sources[MANAGED_GLOSSARY] = self.glossary_path
        return sources

    def _read_local_files(self) -> dict[str, bytes]:
        result: dict[str, bytes] = {}
        for rel, path in self._managed_local_sources().items():
            try:
                result[rel] = path.read_bytes()
            except OSError:
                continue
        return result

    def _local_target_path(self, rel: str) -> Path:
        if rel == MANAGED_GLOSSARY:
            return self.glossary_path
        if rel.startswith(MANAGED_ITEM_DIR + "/"):
            return self.category_dir / rel[len(MANAGED_ITEM_DIR) + 1:]
        return self.data_root / rel

    def _build_remote_url(self, repo_dir: Path | None, explicit: str | None, slug: str, env: dict) -> str:
        if explicit:
            return str(explicit)
        if repo_dir is not None and (repo_dir / ".git").exists():
            result = self._run(["remote", "get-url", "origin"], cwd=repo_dir, env=env, check=False)
            if result.returncode == 0 and result.out.strip():
                return result.out.strip()
        return f"https://github.com/{slug}.git"

    def _ensure_data_repo(self, env: dict) -> Path:
        if self.data_repo is None:
            raise GitHubError("Не задан путь к data-репозиторию (--data-repo)", code="config_error", http_status=400)
        repo_dir = self.data_repo
        if (repo_dir / ".git").exists():
            return repo_dir
        if repo_dir.exists() and any(repo_dir.iterdir()):
            raise GitHubError(
                f"Каталог {repo_dir} занят и не является git-репозиторием. Укажите другой --data-repo.",
                code="config_error",
                http_status=400,
            )
        url = self._build_remote_url(None, self.data_remote_url, self.repo, env)
        self._require_push_auth(url)
        repo_dir.parent.mkdir(parents=True, exist_ok=True)
        result = self._run(["clone", "--quiet", url, str(repo_dir)], env=env, check=False)
        if result.returncode != 0:
            raise GitHubError(
                "Не удалось склонировать data-репозиторий: " + self._clean(result.err or result.out),
                code="git_clone_failed",
                http_status=502,
            )
        return repo_dir

    def _fetch_remote(self, repo_dir: Path, remote_url: str, branch: str, env: dict) -> str:
        refspec = f"+refs/heads/{branch}:refs/remotes/origin/{branch}"
        result = self._run(["fetch", "--quiet", "--no-tags", remote_url, refspec], cwd=repo_dir, env=env, check=False)
        if result.returncode == 0:
            rev = self._run(["rev-parse", f"refs/remotes/origin/{branch}"], cwd=repo_dir, env=env, check=False)
            if rev.returncode == 0 and rev.out.strip():
                return rev.out.strip()
            return ""
        probe = self._run(["ls-remote", "--heads", remote_url, f"refs/heads/{branch}"], cwd=repo_dir, env=env, check=False)
        if probe.returncode == 0 and not probe.out.strip():
            # Ветки ещё нет (пустой репозиторий) — remote считаем пустым.
            return ""
        raise GitHubError(
            "Не удалось получить актуальное состояние GitHub (git fetch): " + self._clean(result.err or probe.err or result.out),
            code="git_fetch_failed",
            http_status=502,
        )

    def _remote_branch_exists(self, repo_dir: Path, remote_url: str, branch: str, env: dict) -> bool:
        result = self._run(["ls-remote", "--heads", remote_url, f"refs/heads/{branch}"], cwd=repo_dir, env=env, check=False)
        return result.returncode == 0 and bool(result.out.strip())

    def _git_tree_managed(self, repo_dir: Path, sha: str, env: dict) -> dict[str, bytes]:
        if not sha:
            return {}
        tree = self._run(["ls-tree", "-r", "--name-only", sha], cwd=repo_dir, env=env)
        files: dict[str, bytes] = {}
        for rel in tree.out.splitlines():
            rel = rel.strip()
            if not _is_managed_path(rel):
                continue
            blob = self._run(["show", f"{sha}:{rel}"], cwd=repo_dir, env=env)
            files[rel] = blob.stdout
        return files

    # -- snapshot (base) --------------------------------------------------
    def _load_snapshot(self) -> tuple[dict[str, bytes] | None, dict | None]:
        state_path = self.state_dir / "state.json"
        base_dir = self.state_dir / "base"
        if not state_path.is_file() or not base_dir.is_dir():
            return None, None
        try:
            state = json.loads(state_path.read_text(encoding="utf-8"))
        except Exception:
            return None, None
        if not isinstance(state, dict):
            return None, None
        if state.get("repo") not in (None, self.repo) or state.get("branch") not in (None, self.branch):
            return None, None
        rels = state.get("base_files")
        if not isinstance(rels, list):
            return None, None
        files: dict[str, bytes] = {}
        for rel in rels:
            if not isinstance(rel, str) or not _is_managed_path(rel):
                continue
            path = base_dir / rel
            if path.is_file():
                files[rel] = path.read_bytes()
        return files, state

    def _scan_snapshot_rels(self, base_dir: Path) -> list[str]:
        if not base_dir.is_dir():
            return []
        rels: list[str] = []
        items = base_dir / MANAGED_ITEM_DIR
        if items.is_dir():
            for path in sorted(items.glob("*.csv")):
                if path.is_file():
                    rels.append(f"{MANAGED_ITEM_DIR}/{path.name}")
        if (base_dir / MANAGED_GLOSSARY).is_file():
            rels.append(MANAGED_GLOSSARY)
        return rels

    def _save_snapshot(self, merged: dict, *, pushed_sha: str, remote_sha: str) -> None:
        base_dir = self.state_dir / "base"
        result = merged["result"]
        for rel in self._scan_snapshot_rels(base_dir):
            if rel not in result:
                try:
                    (base_dir / rel).unlink()
                except OSError:
                    pass
        for rel, data in result.items():
            _write_bytes_atomic(base_dir / rel, data)
        state = {
            "version": 1,
            "repo": self.repo,
            "branch": self.branch,
            "last_push_sha": pushed_sha or "",
            "last_remote_sha": remote_sha or "",
            "last_push_at": self._iso_now(),
            "base_files": sorted(result),
            "base_hashes": {rel: hashlib.sha256(data).hexdigest() for rel, data in sorted(result.items())},
        }
        _write_bytes_atomic(self.state_dir / "state.json", json.dumps(state, ensure_ascii=False, indent=2).encode("utf-8"))

    def _load_base(self, repo_dir: Path, remote_sha: str, env: dict) -> tuple[dict[str, bytes], dict | None, str]:
        snapshot, state = self._load_snapshot()
        if snapshot is not None:
            return snapshot, state, "snapshot"
        local_head = ""
        if (repo_dir / ".git").exists():
            rev = self._run(["rev-parse", "--verify", "HEAD"], cwd=repo_dir, env=env, check=False)
            if rev.returncode == 0:
                local_head = rev.out.strip()
        base_sha = ""
        if remote_sha and local_head:
            mb = self._run(["merge-base", local_head, remote_sha], cwd=repo_dir, env=env, check=False)
            if mb.returncode == 0:
                base_sha = mb.out.strip()
        if base_sha:
            source = "git-head" if base_sha == local_head == remote_sha else "git-merge-base"
            return self._git_tree_managed(repo_dir, base_sha, env), {"base_sha": base_sha}, source
        return {}, None, "empty"

    # -- merge preparation ------------------------------------------------
    def _prepare_data_merge(self, *, require_auth: bool = False) -> dict:
        env = self._git_env()
        repo_dir = self._ensure_data_repo(env)
        remote_url = self._build_remote_url(repo_dir, self.data_remote_url, self.repo, env)
        if require_auth:
            # Для https-remote без токена падаем сразу, не делая сетевых вызовов.
            self._require_push_auth(remote_url)
        remote_sha = self._fetch_remote(repo_dir, remote_url, self.branch, env)
        remote_files = self._git_tree_managed(repo_dir, remote_sha, env)
        local_files = self._read_local_files()
        base_files, state, base_source = self._load_base(repo_dir, remote_sha, env)
        merged = merge_managed_files(base_files, local_files, remote_files)
        warnings = list(merged["warnings"])
        if base_source == "empty" and (local_files or remote_files):
            warnings.append(
                "Не найден общий base-снимок с GitHub: файлы объединены как «добавленные с двух сторон» — "
                "непустые переводы на GitHub имеют приоритет над локальными правками тех же полей."
            )
        if base_source == "snapshot" and state:
            warnings = warnings  # snapshot is authoritative for "что изменилось с прошлого push"
        merged["warnings"] = warnings
        return {
            "env": env,
            "repo": repo_dir,
            "remote_url": remote_url,
            "remote_sha": remote_sha,
            "remote_files": remote_files,
            "local_files": local_files,
            "base_files": base_files,
            "base_source": base_source,
            "state": state,
            "merged": merged,
        }

    def _preview_payload(self, ctx: dict, *, kind: str) -> dict:
        merged = ctx["merged"]
        return {
            "ok": True,
            "dry_run": True,
            "kind": kind,
            "repo": self.repo,
            "branch": self.branch,
            "base": self.branch,
            "data_repo": str(self.data_repo or ""),
            "remote_sha": ctx["remote_sha"],
            "base_source": ctx["base_source"],
            "needs_merge": merged["needs_merge"],
            "remote_changed": merged["remote_changed"],
            "local_changed": merged["local_changed"],
            "has_changes": merged["has_changes"],
            "merge_warning": merged["needs_merge"],
            "files_to_push": merged["files_to_push"],
            "remote_changed_files": merged["remote_changed_files"],
            "local_changed_files": merged["local_changed_files"],
            "summary": merged["summary"],
            "warnings": merged["warnings"][:30],
            "report": public_merge_report(merged),
            "token_available": bool(self.token),
            "token_required": _is_http_url(ctx["remote_url"]),
        }

    # -- local sync / backup ----------------------------------------------
    def _create_backup(self, local_files: dict[str, bytes], merged: dict, reason: str) -> Path:
        stamp = self._stamp()
        base = self.backup_dir / f"github-push-{stamp}"
        counter = 2
        while base.exists():
            base = self.backup_dir / f"github-push-{stamp}-{counter}"
            counter += 1
        try:
            for rel, data in local_files.items():
                target = base / "files" / rel
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(data)
            report = public_merge_report(merged)
            report["backup"] = {"created_at": self._iso_now(), "reason": reason, "repo": self.repo, "branch": self.branch}
            (base / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        except OSError as exc:
            raise GitHubError(
                f"Не удалось создать резервную копию перед merge ({self.backup_dir}): {exc}",
                code="backup_failed",
                http_status=500,
            ) from None
        return base

    def _apply_local_result(self, merged: dict, *, backup_reason: bool) -> dict:
        """Write merged files into Studio data dir (with backup + rollback on failure)."""
        result = merged["result"]
        local_files = self._read_local_files()
        changes: list[tuple[str, Path, bytes | None, bytes | None]] = []
        for rel in sorted(set(local_files) | set(result)):
            old = local_files.get(rel)
            new = result.get(rel)
            if new is None and old is None:
                continue
            if new is not None and old is not None:
                if _csv_content_equal(_parse_csv_bytes(old), _parse_csv_bytes(new)):
                    continue  # только форматирование — не перезаписываем
            changes.append((rel, self._local_target_path(rel), old, new))

        backup_path: Path | None = None
        if changes or backup_reason:
            backup_path = self._create_backup(local_files, merged, "merge/sync перед изменением локальных файлов")

        written: list[str] = []
        deleted: list[str] = []
        applied: list[tuple[Path, bytes | None]] = []
        try:
            for rel, target, old, new in changes:
                target.parent.mkdir(parents=True, exist_ok=True)
                if new is None:
                    target.unlink(missing_ok=True)
                    deleted.append(rel)
                else:
                    _write_bytes_atomic(target, new)
                    written.append(rel)
                applied.append((target, old))
        except OSError as exc:
            # Откат уже применённых файлов из исходных байтов.
            for target, old in reversed(applied):
                try:
                    if old is None:
                        target.unlink(missing_ok=True)
                    else:
                        _write_bytes_atomic(target, old)
                except OSError:
                    pass
            raise GitHubError(
                "Не удалось обновить локальные файлы после push"
                + (f"; резервная копия: {backup_path}" if backup_path else "")
                + f": {exc}",
                code="local_sync_failed",
                http_status=500,
                details={"backup_dir": str(backup_path) if backup_path else None},
            ) from None
        return {
            "backup_dir": str(backup_path) if backup_path else None,
            "local_written": written,
            "local_deleted": deleted,
            "local_changes": len(changes),
        }

    # -- git commit + push -------------------------------------------------
    def _build_commit_message(self, merged: dict, user_message: str | None, *, kind: str = "data") -> tuple[str, str]:
        summary = merged["summary"]
        files = merged["files_to_push"]
        default_title = (
            "Studio: обновить данные переводов"
            if kind == "data"
            else "Studio: обновить SkyTranslate Studio"
        )
        title = default_title
        body_lines: list[str] = []
        if user_message and str(user_message).strip():
            lines = [line.rstrip() for line in str(user_message).strip().splitlines()]
            title = lines[0][:160] or default_title
            body_lines = [line for line in lines[1:] if line.strip()]
        if kind == "data":
            if files:
                shown = ", ".join(files[:12]) + ("…" if len(files) > 12 else "")
                body_lines.append(f"Files: {shown}")
            body_lines.append(
                "Merged remote changes: "
                + ("yes" if merged["needs_merge"] else "no")
                + f"; saved local edits: {summary['cells_local_applied'] + summary['conflicts_saved_local']}"
                + f"; GitHub translations prioritized: {summary['cells_remote_applied'] + summary['conflicts_taken_remote']}"
            )
            if merged["needs_merge"]:
                body_lines.append(
                    "Three-way merge: local edits preserved; for fields already translated on GitHub the GitHub version wins."
                )
            body_lines.append("Created with SkyTranslate Studio.")
        else:
            body_lines.append("Updated Studio files: " + ", ".join(files[:12]))
            body_lines.append("Created with SkyTranslate Studio.")
        return title, "\n".join(body_lines)

    def _commit_and_push(
        self,
        env: dict,
        repo_dir: Path,
        remote_url: str,
        remote_sha: str,
        files: dict[str, bytes],
        target_ref: str,
        message: str | None,
        *,
        kind: str = "data",
        merged: dict | None = None,
        prune_managed: bool = True,
    ) -> str | None:
        """Commit `files` on top of remote_sha in a temp worktree and push.

        Returns commit SHA, or None when there are no changes. Never touches the
        main working tree of `repo_dir`.
        """
        parent = Path(tempfile.mkdtemp(prefix="skytranslate-git-"))
        worktree = parent / "wt"
        created_worktree = False
        try:
            if remote_sha:
                added = self._run(
                    ["worktree", "add", "--detach", "--quiet", str(worktree), remote_sha],
                    cwd=repo_dir,
                    env=env,
                    check=False,
                )
                if added.returncode != 0:
                    raise GitHubError(
                        "Не удалось создать временное рабочее дерево git: " + self._clean(added.err or added.out),
                        code="git_error",
                        http_status=502,
                    )
                created_worktree = True
            else:
                worktree.mkdir(parents=True, exist_ok=True)
                self._run(["init", "--quiet", "-b", target_ref, str(worktree)], cwd=worktree, env=env)

            # Записываем итоговые файлы.
            for rel, data in files.items():
                target = worktree / rel
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(data)

            # Для данных: удаляем управляемые CSV, которых нет в итоговом результате.
            if prune_managed:
                existing: list[str] = []
                items_dir = worktree / MANAGED_ITEM_DIR
                if items_dir.is_dir():
                    for path in sorted(items_dir.glob("*.csv")):
                        if path.is_file():
                            existing.append(f"{MANAGED_ITEM_DIR}/{path.name}")
                if (worktree / MANAGED_GLOSSARY).is_file():
                    existing.append(MANAGED_GLOSSARY)
                for rel in existing:
                    if rel not in files:
                        try:
                            (worktree / rel).unlink()
                        except OSError:
                            pass

            self._run(["add", "-A"], cwd=worktree, env=env)
            diff = self._run(["diff", "--cached", "--quiet"], cwd=worktree, env=env, check=False)
            if diff.returncode == 0:
                return None  # нет изменений относительно remote_sha

            if kind == "data" and merged is not None:
                title, body = self._build_commit_message(merged, message, kind="data")
            else:
                title = "Studio: обновить SkyTranslate Studio"
                body = ""
                if message and str(message).strip():
                    lines = [line.rstrip() for line in str(message).strip().splitlines()]
                    title = lines[0][:160] or title
                    body = "\n".join(line for line in lines[1:] if line.strip())
                if not body:
                    body = "Updated Studio files: " + ", ".join(sorted(files)) + "\n\nCreated with SkyTranslate Studio."

            self._run(
                [
                    "-c",
                    f"user.name={self.git_user_name}",
                    "-c",
                    f"user.email={self.git_user_email}",
                    "commit",
                    "--quiet",
                    "-m",
                    title,
                    "-m",
                    body,
                ],
                cwd=worktree,
                env=env,
            )
            sha = self._run(["rev-parse", "HEAD"], cwd=worktree, env=env).out.strip()
            push = self._run(["push", "--quiet", remote_url, f"HEAD:refs/heads/{target_ref}"], cwd=worktree, env=env, check=False)
            if push.returncode != 0:
                detail = self._clean(push.err or push.out)
                hint = ""
                low = detail.lower()
                if "non-fast-forward" in low or "fetch first" in low or "rejected" in low:
                    hint = " (ветка на GitHub успела измениться — повторите операцию, слияние будет выполнено заново)"
                raise GitHubError(
                    f"Не удалось запушить ветку {target_ref} в GitHub: {detail}{hint}",
                    code="git_push_failed",
                    http_status=502,
                )
            return sha
        finally:
            if created_worktree:
                self._run(["worktree", "remove", "--force", str(worktree)], cwd=repo_dir, env=env, check=False)
                self._run(["worktree", "prune"], cwd=repo_dir, env=env, check=False)
            shutil.rmtree(parent, ignore_errors=True)

    def _ff_local_repo(self, repo_dir: Path, target_sha: str, env: dict) -> tuple[bool, str | None]:
        """Best-effort fast-forward of the owner's data-repo clone after push."""
        if not target_sha or not (repo_dir / ".git").exists():
            return False, None
        head_res = self._run(["rev-parse", "--verify", "HEAD"], cwd=repo_dir, env=env, check=False)
        if head_res.returncode != 0:
            return False, None
        head = head_res.out.strip()
        if head == target_sha:
            return True, None
        dirty = self._run(["status", "--porcelain", "--untracked-files=no"], cwd=repo_dir, env=env, check=False)
        if dirty.returncode == 0 and dirty.out.strip():
            return False, "в локальном data-репозитории есть незакоммиченные изменения — рабочая копия не обновлена (сделайте git pull вручную)"
        ancestor = self._run(["merge-base", "--is-ancestor", head, target_sha], cwd=repo_dir, env=env, check=False)
        if ancestor.returncode != 0:
            return False, "локальная ветка data-репозитория разошлась с GitHub — обновите её вручную (git pull)"
        merged = self._run(["merge", "--ff-only", "--quiet", target_sha], cwd=repo_dir, env=env, check=False)
        if merged.returncode != 0:
            return False, self._clean(merged.err or merged.out) or "не удалось выполнить fast-forward"
        return True, None

    # -- push data ---------------------------------------------------------
    def push_data(self, *, dry_run: bool = False, message: str | None = None) -> dict:
        ctx = self._prepare_data_merge(require_auth=not dry_run)
        merged = ctx["merged"]
        preview = self._preview_payload(ctx, kind="push")
        if dry_run:
            preview["message"] = self._preview_message(merged)
            return preview

        self._require_push_auth(ctx["remote_url"])
        commit_sha: str | None = None
        if merged["has_changes"]:
            commit_sha = self._commit_and_push(
                ctx["env"],
                ctx["repo"],
                ctx["remote_url"],
                ctx["remote_sha"],
                merged["result"],
                self.branch,
                message,
                kind="data",
                merged=merged,
                prune_managed=True,
            )
        pushed = bool(commit_sha)
        commit_url = f"https://github.com/{self.repo}/commit/{commit_sha}" if commit_sha else None

        try:
            backup = self._apply_local_result(merged, backup_reason=bool(merged["remote_changed"]))
            self._save_snapshot(
                merged,
                pushed_sha=commit_sha or ctx["remote_sha"],
                remote_sha=commit_sha or ctx["remote_sha"],
            )
        except GitHubError as exc:
            exc.details.update(
                {
                    "pushed": pushed,
                    "commit": commit_sha,
                    "commit_url": commit_url,
                    "branch": self.branch,
                    "repo": self.repo,
                }
            )
            raise

        warnings = list(merged["warnings"])
        ff_ok, ff_note = self._ff_local_repo(ctx["repo"], commit_sha or ctx["remote_sha"], ctx["env"])
        if not ff_ok and ff_note:
            warnings.append("Локальный data-репозиторий: " + ff_note)

        result = dict(preview)
        result.update(
            {
                "dry_run": False,
                "pushed": pushed,
                "commit": commit_sha,
                "commit_url": commit_url,
                "branch_url": f"https://github.com/{self.repo}/tree/{self.branch}",
                "remote_sha_after": commit_sha or ctx["remote_sha"],
                "local_synced": True,
                "backup_dir": backup["backup_dir"],
                "local_written": backup["local_written"],
                "local_deleted": backup["local_deleted"],
                "warnings": warnings[:30],
                "warnings_total": len(warnings),
                "message": self._push_message(merged, commit_sha),
            }
        )
        return result

    def _preview_message(self, merged: dict) -> str:
        if merged["needs_merge"]:
            return (
                "База на GitHub изменилась с момента последней синхронизации — потребуется объединение (merge). "
                "Локальные правки сохранятся; поля, уже переведённые на GitHub, получат приоритет GitHub."
            )
        if merged["has_changes"]:
            return "GitHub-база не менялась. Локальные изменения будут отправлены новым коммитом."
        return "Изменений для отправки нет — база уже совпадает с GitHub."

    def _push_message(self, merged: dict, commit_sha: str | None) -> str:
        summary = merged["summary"]
        if commit_sha:
            message = f"Изменения отправлены в GitHub: {self.repo}@{self.branch}, коммит {commit_sha[:10]}."
            if merged["needs_merge"]:
                message += (
                    f" GitHub-изменения объединены: сохранено локально "
                    f"{summary['cells_local_applied'] + summary['conflicts_saved_local']}, "
                    f"взято с GitHub {summary['cells_remote_applied'] + summary['conflicts_taken_remote']}."
                )
            return message
        if merged["needs_merge"]:
            return (
                "GitHub-база обновилась и объединена с локальной; новых изменений для отправки нет "
                "(локальные файлы синхронизированы с GitHub)."
            )
        return "Нет изменений для отправки — база уже совпадает с GitHub."

    # -- PR helpers --------------------------------------------------------
    def _validate_branch(self, branch: str | None, *, repo_label: str = "data") -> str:
        prefix = self.pr_branch_prefix
        name = str(branch or "").strip()
        if not name:
            name = f"{prefix}{self._stamp()}"
        if not name.startswith(prefix):
            raise GitHubError(
                f"Имя ветки должно начинаться с «{prefix}»: {name!r}",
                code="bad_branch",
                http_status=400,
            )
        if (
            not re.fullmatch(r"[A-Za-z0-9._/-]+", name)
            or ".." in name
            or "//" in name
            or name.endswith("/")
            or name.endswith(".lock")
            or len(name) > 120
        ):
            raise GitHubError(f"Недопустимое имя ветки: {name!r}", code="bad_branch", http_status=400)
        if name in (self.branch, self.code_branch):
            raise GitHubError("Имя ветки PR не может совпадать с основной веткой", code="bad_branch", http_status=400)
        return name

    def _unique_pr_branch(self, repo_dir: Path, remote_url: str, branch: str | None, env: dict, *, prefix_kind: str = "data") -> str:
        name = self._validate_branch(branch, repo_label=prefix_kind)
        base_name = name
        attempt = 1
        while self._remote_branch_exists(repo_dir, remote_url, name, env):
            attempt += 1
            name = f"{base_name}-{secrets.token_hex(2)}"
            if attempt > 6:
                break
        return name

    def _create_pr_api(self, *, title: str, head: str, base: str, body: str, repo: str | None = None) -> dict:
        self._require_token()
        target_repo = repo or self.repo
        url = f"{self.api_base}/repos/{target_repo}/pulls"
        payload = {"title": title, "head": head, "base": base, "body": body, "draft": False}
        status, data = self._api("POST", url, payload)
        if status not in (200, 201) or not isinstance(data, dict):
            message = ""
            if isinstance(data, dict):
                message = str(data.get("message") or "")
                errors = data.get("errors")
                if errors:
                    try:
                        message += " " + json.dumps(errors, ensure_ascii=False)
                    except Exception:
                        pass
            message = self._clean(message or f"HTTP {status}")
            hint = ""
            if status in (401, 403):
                hint = " Проверьте токен и права (Contents: Read and write, Pull requests: Read and write)."
            elif "already exists" in message.lower() or status == 422:
                hint = " Возможно, PR для этой ветки уже существует или ветка защищена."
            raise GitHubError(
                f"GitHub API не создал pull request (HTTP {status}): {message}.{hint}",
                code="api_error",
                http_status=502 if status >= 500 else 400,
            )
        return data

    def _default_pr_body(self, merged: dict | None, *, kind: str, changed_files: list[str] | None = None, branch: str = "") -> str:
        lines: list[str] = []
        if kind == "data" and merged is not None:
            summary = merged["summary"]
            lines.append("## Что изменено")
            lines.append("")
            lines.append("- Обновлена база переводов SkyTranslate Studio (CSV + glossary).")
            if merged["needs_merge"]:
                lines.append("- Ветка создана от актуального `" + self.branch + "`; изменения с GitHub объединены с локальными (3-way merge).")
            if merged["files_to_push"]:
                lines.append("- Файлы: " + ", ".join(f"`{rel}`" for rel in merged["files_to_push"][:20]) + ("…" if len(merged["files_to_push"]) > 20 else ""))
            lines.append("")
            lines.append("## Правила объединения")
            lines.append("")
            lines.append("- Локальные правки пользователя сохраняются.")
            lines.append("- Если поле уже переведено на GitHub (`ru_name`, `ru_lore` и др.), приоритет у версии GitHub.")
            lines.append(
                f"- Сохранено локально: {summary['conflicts_saved_local']} конфликт(ов); "
                f"взято с GitHub: {summary['conflicts_taken_remote']} конфликт(ов); "
                f"добавлено строк: {summary['rows_added_local']} локально / {summary['rows_added_remote']} с GitHub."
            )
            lines.append("")
            lines.append("## Проверка")
            lines.append("")
            lines.append("- [ ] Просмотреть изменённые CSV и при необходимости запустить `tools/publish_data.py` для data-релиза.")
            lines.append("")
            lines.append("_Создано через SkyTranslate Studio._")
        else:
            lines.append("## Что изменено")
            lines.append("")
            lines.append("- Обновлена SkyTranslate Studio: `tools/translate_studio.py`, `tools/translate_studio.html` и тесты.")
            lines.append("- Добавлены кнопки «Запушить на GitHub» и «Пул-реквест» (3-way merge базы, PR через GitHub API).")
            for rel in (changed_files or []):
                lines.append(f"- `{rel}`")
            lines.append("")
            lines.append("_Создано через SkyTranslate Studio._")
        return "\n".join(lines)

    def _pr_commit_message(self, title: str | None, merged: dict | None, *, kind: str, files: dict, branch: str) -> str | None:
        if title and str(title).strip():
            return str(title).strip()
        if kind == "data":
            return None  # _build_commit_message сформирует стандартное сообщение
        return f"Studio: обновить SkyTranslate Studio ({branch})"

    # -- PR data -----------------------------------------------------------
    def create_pull_request(self, *, dry_run: bool = False, title: str | None = None, body: str | None = None, branch: str | None = None) -> dict:
        if not dry_run:
            self._require_token()
        ctx = self._prepare_data_merge(require_auth=not dry_run)
        merged = ctx["merged"]
        preview = self._preview_payload(ctx, kind="data_pr")
        proposed = branch or f"{self.pr_branch_prefix}{self._stamp()}"
        preview["proposed_branch"] = proposed
        preview["pr_base"] = self.branch
        preview["token_required"] = True
        if dry_run:
            preview["message"] = (
                "PR будет создан из ветки с объединённой базой; direct push в основную ветку не выполняется."
                if merged["has_changes"]
                else "Нет изменений для PR: объединённая база совпадает с GitHub."
            )
            return preview

        self._require_push_auth(ctx["remote_url"])
        if not merged["has_changes"]:
            return {
                "ok": True,
                "created": False,
                "no_changes": True,
                "dry_run": False,
                "kind": "data_pr",
                "repo": self.repo,
                "base": self.branch,
                "pr_url": None,
                "pr_number": None,
                "branch": None,
                "commit": None,
                "needs_merge": merged["needs_merge"],
                "report": preview["report"],
                "summary": merged["summary"],
                "message": "Нет изменений для pull request: объединённая база совпадает с GitHub.",
                "warnings": merged["warnings"][:30],
            }

        pr_branch = self._unique_pr_branch(ctx["repo"], ctx["remote_url"], proposed, ctx["env"])
        commit_sha = self._commit_and_push(
            ctx["env"],
            ctx["repo"],
            ctx["remote_url"],
            ctx["remote_sha"],
            merged["result"],
            pr_branch,
            self._pr_commit_message(title, merged, kind="data", files=merged["result"], branch=pr_branch),
            kind="data",
            merged=merged,
            prune_managed=True,
        )
        if not commit_sha:
            return {
                "ok": True,
                "created": False,
                "no_changes": True,
                "dry_run": False,
                "kind": "data_pr",
                "repo": self.repo,
                "base": self.branch,
                "pr_url": None,
                "pr_number": None,
                "branch": None,
                "commit": None,
                "message": "Нет изменений для pull request.",
                "report": preview["report"],
                "summary": merged["summary"],
                "warnings": merged["warnings"][:30],
            }
        pr_title = (title or "Studio: обновление базы переводов").strip()[:200]
        pr_body = (body or "").strip() or self._default_pr_body(merged, kind="data", branch=pr_branch)
        try:
            pr = self._create_pr_api(title=pr_title, head=pr_branch, base=self.branch, body=pr_body, repo=self.repo)
        except GitHubError as exc:
            exc.details.update(
                {
                    "pushed_branch": True,
                    "branch": pr_branch,
                    "commit": commit_sha,
                    "repo": self.repo,
                    "branch_url": f"https://github.com/{self.repo}/tree/{pr_branch}",
                }
            )
            raise
        return {
            "ok": True,
            "created": True,
            "no_changes": False,
            "dry_run": False,
            "kind": "data_pr",
            "repo": self.repo,
            "base": self.branch,
            "branch": pr_branch,
            "commit": commit_sha,
            "pr_url": pr.get("html_url"),
            "pr_number": pr.get("number"),
            "needs_merge": merged["needs_merge"],
            "merge_warning": merged["needs_merge"],
            "report": preview["report"],
            "summary": merged["summary"],
            "warnings": merged["warnings"][:30],
            "message": f"Pull request создан: {pr.get('html_url') or pr_branch}",
        }

    # -- PR studio ---------------------------------------------------------
    def _prepare_studio_pr(self, branch: str | None) -> dict:
        env = self._git_env()
        code_dir = self.code_repo_dir
        if not code_dir or not (code_dir / ".git").exists():
            raise GitHubError(
                f"Репозиторий кода не найден (нет .git): {code_dir}. Укажите --code-repo-dir.",
                code="config_error",
                http_status=400,
            )
        code_url = self._build_remote_url(code_dir, self.code_remote_url, self.code_repo, env)
        remote_sha = self._fetch_remote(code_dir, code_url, self.code_branch, env)
        if not remote_sha:
            raise GitHubError(
                f"Ветка {self.code_branch} не найдена в репозитории кода {self.code_repo}",
                code="git_fetch_failed",
                http_status=502,
            )
        files: dict[str, bytes] = {}
        changed: list[str] = []
        same: list[str] = []
        missing: list[str] = []
        for rel in self.studio_files:
            local = code_dir / rel
            if not local.is_file():
                missing.append(rel)
                continue
            data = local.read_bytes()
            exists = self._run(["cat-file", "-e", f"{remote_sha}:{rel}"], cwd=code_dir, env=env, check=False)
            remote_data = None
            if exists.returncode == 0:
                remote_data = self._run(["show", f"{remote_sha}:{rel}"], cwd=code_dir, env=env).stdout
            if remote_data != data:
                changed.append(rel)
                files[rel] = data
            else:
                same.append(rel)
        warnings: list[str] = []
        if missing:
            warnings.append("Локально не найдены и не попадут в PR: " + ", ".join(missing))
        if not (code_dir / "tools/translate_studio.py").is_file() or not (code_dir / "tools/translate_studio.html").is_file():
            raise GitHubError("В репозитории кода не найдены tools/translate_studio.py / .html", code="config_error", http_status=400)
        proposed = branch or f"{self.pr_branch_prefix}{self._stamp()}"
        return {
            "env": env,
            "repo": code_dir,
            "remote_url": code_url,
            "remote_sha": remote_sha,
            "files": files,
            "changed": changed,
            "same": same,
            "missing": missing,
            "warnings": warnings,
            "proposed_branch": proposed,
        }

    def create_studio_pr(self, *, dry_run: bool = False, title: str | None = None, body: str | None = None, branch: str | None = None) -> dict:
        if not dry_run:
            self._require_token()
        ctx = self._prepare_studio_pr(branch)
        preview = {
            "ok": True,
            "dry_run": True,
            "kind": "studio_pr",
            "repo": self.code_repo,
            "base": self.code_branch,
            "proposed_branch": ctx["proposed_branch"],
            "changed_files": ctx["changed"],
            "unchanged_files": ctx["same"],
            "missing_files": ctx["missing"],
            "has_changes": bool(ctx["changed"]),
            "studio_files": self.studio_files,
            "warnings": ctx["warnings"],
            "token_available": bool(self.token),
            "token_required": True,
            "message": (
                "Будет создана ветка и PR в репозиторий кода SkyTranslate только с файлами Studio; данные не затрагиваются."
                if ctx["changed"]
                else "Студия уже совпадает с версией в GitHub — изменений для PR нет."
            ),
        }
        if dry_run:
            return preview
        self._require_push_auth(ctx["remote_url"])
        if not ctx["changed"]:
            return {
                "ok": True,
                "created": False,
                "no_changes": True,
                "dry_run": False,
                "kind": "studio_pr",
                "repo": self.code_repo,
                "base": self.code_branch,
                "branch": None,
                "pr_url": None,
                "pr_number": None,
                "commit": None,
                "changed_files": [],
                "unchanged_files": ctx["same"],
                "missing_files": ctx["missing"],
                "warnings": ctx["warnings"],
                "message": "Студия уже совпадает с версией в GitHub — изменений для pull request нет.",
            }

        pr_branch = self._unique_pr_branch(ctx["repo"], ctx["remote_url"], ctx["proposed_branch"], ctx["env"], prefix_kind="studio")
        commit_sha = self._commit_and_push(
            ctx["env"],
            ctx["repo"],
            ctx["remote_url"],
            ctx["remote_sha"],
            ctx["files"],
            pr_branch,
            self._pr_commit_message(title, None, kind="studio", files=ctx["files"], branch=pr_branch),
            kind="studio",
            merged=None,
            prune_managed=False,
        )
        if not commit_sha:
            return {
                "ok": True,
                "created": False,
                "no_changes": True,
                "dry_run": False,
                "kind": "studio_pr",
                "repo": self.code_repo,
                "base": self.code_branch,
                "branch": None,
                "pr_url": None,
                "pr_number": None,
                "commit": None,
                "changed_files": [],
                "unchanged_files": ctx["same"],
                "missing_files": ctx["missing"],
                "warnings": ctx["warnings"],
                "message": "Нет изменений для pull request.",
            }
        pr_title = (title or "Studio: кнопки GitHub push/PR и 3-way merge базы").strip()[:200]
        pr_body = (body or "").strip() or self._default_pr_body(None, kind="studio", changed_files=ctx["changed"], branch=pr_branch)
        try:
            pr = self._create_pr_api(title=pr_title, head=pr_branch, base=self.code_branch, body=pr_body, repo=self.code_repo)
        except GitHubError as exc:
            exc.details.update(
                {
                    "pushed_branch": True,
                    "branch": pr_branch,
                    "commit": commit_sha,
                    "repo": self.code_repo,
                    "branch_url": f"https://github.com/{self.code_repo}/tree/{pr_branch}",
                }
            )
            raise
        return {
            "ok": True,
            "created": True,
            "no_changes": False,
            "dry_run": False,
            "kind": "studio_pr",
            "repo": self.code_repo,
            "base": self.code_branch,
            "branch": pr_branch,
            "commit": commit_sha,
            "pr_url": pr.get("html_url"),
            "pr_number": pr.get("number"),
            "changed_files": ctx["changed"],
            "unchanged_files": ctx["same"],
            "missing_files": ctx["missing"],
            "warnings": ctx["warnings"],
            "message": f"Pull request со Studio создан: {pr.get('html_url') or pr_branch}",
        }


def read_github_token(token_file: str | Path | None = None) -> str:
    """Токен GitHub: --token-file, затем GITHUB_TOKEN/GH_TOKEN, затем ~/.config/skytranslate/github_token.

    Порядок совпадает с tools/publish_data.py, чтобы кнопки Studio и публикация
    data-релиза использовали один и тот же токен.
    """
    candidates: list[Path] = []
    if token_file:
        candidates.append(Path(token_file).expanduser())
    for path in candidates:
        try:
            if path.is_file():
                value = path.read_text(encoding="utf-8").strip()
                if value:
                    return value
        except OSError:
            continue
    for env_name in ("GITHUB_TOKEN", "GH_TOKEN"):
        value = (os.environ.get(env_name) or "").strip()
        if value:
            return value
    default_path = Path.home() / ".config" / "skytranslate" / "github_token"
    try:
        if default_path.is_file():
            value = default_path.read_text(encoding="utf-8").strip()
            if value:
                return value
    except OSError:
        pass
    return ""


class StudioHandler(BaseHTTPRequestHandler):
    store: StudioStore
    token: str
    html_bytes: bytes
    github: GitHubSync | None = None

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

        if path in ("/api/push-github", "/api/pull-request", "/api/share-studio"):
            self._handle_github(path, payload)
            return

        self._json(404, {"ok": False, "error": "Not found"})

    def _sanitize_github_text(self, text: object) -> str:
        value = str(text or "")
        token = getattr(self.github, "token", "") if self.github else ""
        if token:
            value = value.replace(token, "***")
        return re.sub(r"(gh[pousr]_[A-Za-z0-9_]{10,}|github_pat_[A-Za-z0-9_]{10,})", "***", value)

    def _github_error(self, exc: Exception) -> None:
        if isinstance(exc, GitHubError):
            payload = {"ok": False, "error": self._sanitize_github_text(exc), "code": exc.code}
            payload.update(exc.details)
            self._json(exc.http_status, payload)
            return
        self._json(500, {"ok": False, "error": self._sanitize_github_text(exc)})

    def _handle_github(self, path: str, payload: dict) -> None:
        github = self.github
        if github is None:
            self._json(
                503,
                {
                    "ok": False,
                    "code": "not_configured",
                    "error": "GitHub-интеграция не настроена: Studio запущен без GitHubSync",
                },
            )
            return
        dry_run = bool(payload.get("dry_run", False))
        try:
            # Держим блокировку store на время операции: автосохранение из UI
            # не должно перезаписать файлы, которые merge обновляет на диске.
            with self.store.lock:
                if path == "/api/push-github":
                    result = github.push_data(
                        dry_run=dry_run,
                        message=(str(payload.get("message") or "").strip() or None),
                    )
                    if not dry_run:
                        self.store.reload()
                elif path == "/api/pull-request":
                    result = github.create_pull_request(
                        dry_run=dry_run,
                        title=(str(payload.get("title") or "").strip() or None),
                        body=(str(payload.get("body") or "").strip() or None),
                        branch=(str(payload.get("branch") or "").strip() or None),
                    )
                else:
                    result = github.create_studio_pr(
                        dry_run=dry_run,
                        title=(str(payload.get("title") or "").strip() or None),
                        body=(str(payload.get("body") or "").strip() or None),
                        branch=(str(payload.get("branch") or "").strip() or None),
                    )
            self._json(200, result)
        except GitHubError as exc:
            self._github_error(exc)
        except Exception as exc:
            self._github_error(exc)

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


def _code_repo_is_usable(path: Path) -> bool:
    """Есть ли в каталоге git-клон с коммитом и файлами Studio (для PR студии)."""
    try:
        if not (path / ".git").exists():
            return False
        if not (path / "tools" / "translate_studio.py").is_file() or not (path / "tools" / "translate_studio.html").is_file():
            return False
        r = subprocess.run(
            ["git", "-C", str(path), "rev-parse", "--verify", "HEAD"],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            timeout=5,
        )
        return r.returncode == 0
    except Exception:
        return False


def _resolve_code_repo_dir(requested: Path | str | None) -> Path:
    """Каталог клона кода для PR студии.

    Если Studio запущена из рабочей копии проекта (например, ~/SkyTranslate), где .git
    может быть пустым/несовместимым по формату объектов, берём соседний полноценный
    клон ~/SkyTranslate-code (тот же origin), чтобы кнопка «Предложить студию» работала.
    """
    path = Path(requested).expanduser().resolve() if requested else ROOT_DIR
    if _code_repo_is_usable(path):
        return path
    for alt in (ROOT_DIR, ROOT_DIR.parent / "SkyTranslate-code"):
        try:
            alt_r = alt.resolve()
        except OSError:
            continue
        if alt_r != path and _code_repo_is_usable(alt_r):
            return alt_r
    return path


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
    parser.add_argument(
        "--data-repo",
        default=str(DEFAULT_DATA_REPO),
        help="Путь к локальному git-клону SkyTranslate-data (по умолчанию ../SkyTranslate-data)",
    )
    parser.add_argument("--repo", default=DEFAULT_DATA_REPO_SLUG, help="GitHub-репозиторий данных (owner/name)")
    parser.add_argument("--branch", default="main", help="Ветка GitHub-репозитория данных (по умолчанию main)")
    parser.add_argument(
        "--token-file",
        default=None,
        help="Файл с токеном GitHub (по умолчанию ~/.config/skytranslate/github_token или GITHUB_TOKEN)",
    )
    parser.add_argument("--data-remote-url", default=None, help="Явный URL remote для данных (по умолчанию origin из --data-repo)")
    parser.add_argument(
        "--code-repo-dir",
        default=str(ROOT_DIR),
        help="Локальный git-клон репозитория кода для PR студии (по умолчанию каталог Studio или соседний SkyTranslate-code)",
    )
    parser.add_argument("--code-repo", default=DEFAULT_CODE_REPO_SLUG, help="GitHub-репозиторий кода (owner/name) для PR студии")
    parser.add_argument("--code-branch", default="main", help="Основная ветка репозитория кода (по умолчанию main)")
    parser.add_argument("--pr-branch-prefix", default="studio/", help="Префикс веток для pull request (по умолчанию studio/)")
    parser.add_argument("--code-remote-url", default=None, help="Явный URL remote для репозитория кода")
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
    token = read_github_token(args.token_file)
    StudioHandler.github = GitHubSync(
        category_dir=cat_dir,
        glossary_path=glossary_path,
        data_repo=Path(args.data_repo).expanduser() if args.data_repo else None,
        repo=args.repo,
        branch=args.branch,
        token=token,
        code_repo_dir=_resolve_code_repo_dir(args.code_repo_dir),
        code_repo=args.code_repo,
        code_branch=args.code_branch,
        pr_branch_prefix=args.pr_branch_prefix,
        data_remote_url=args.data_remote_url,
        code_remote_url=args.code_remote_url,
    )
    server.daemon_threads = True
    print(f"SkyTranslate Studio: {url}")
    print(
        f"Data dir: {cat_dir} "
        f"({len(StudioHandler.store.item_files)} category files)"
    )
    print(
        f"GitHub: {args.repo}@{args.branch} · data-repo: {StudioHandler.github.data_repo} · "
        f"токен: {'найден' if token else 'не найден'} · PR студии: {args.code_repo}@{args.code_branch} "
        f"(code-repo: {StudioHandler.github.code_repo_dir})"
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
