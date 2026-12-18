#!/usr/bin/env python3
"""Tests for SkyTranslate Studio GitHub sync (3-way merge, push, pull requests).

Everything runs against temporary directories and local bare git remotes;
GitHub API calls are mocked. No network and no real token are used.

Run:
    python3 -m unittest tools/test_translate_studio_git.py -v
    python3 tools/test_translate_studio_git.py -v
"""
from __future__ import annotations

import json
import os
import queue
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from http.server import ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import translate_studio as ts  # noqa: E402

ITEM_FIELDS = ["id", "name_en", "ru_name", "name_status", "ru_lore", "lore_status"]
ABILITY_FIELDS = ["name_en", "ru_name", "items", "item_count", "example_line"]
STATS_FIELDS = ["category", "english", "russian", "alt_russian", "icon", "base", "cap", "note"]
GLOSSARY_FIELDS = ["term_en", "term_ru", "status", "variants", "source", "notes", "wiki_url"]
MISC = "items_by_category/misc.csv"
STUDIO_TOKEN = "studio-test-token"


# ---------------------------------------------------------------------------
# helpers
# ---------------------------------------------------------------------------


def item_row(id_, name_en, ru_name="", name_status="TODO", ru_lore="", lore_status="TODO"):
    return {
        "id": id_,
        "name_en": name_en,
        "ru_name": ru_name,
        "name_status": name_status,
        "ru_lore": ru_lore,
        "lore_status": lore_status,
    }


def ability_row(name_en, ru_name=""):
    return {"name_en": name_en, "ru_name": ru_name, "items": "", "item_count": "0", "example_line": name_en}


def stats_row(category, english, russian="", alt_russian=""):
    return {
        "category": category,
        "english": english,
        "russian": russian,
        "alt_russian": alt_russian,
        "icon": "",
        "base": "",
        "cap": "",
        "note": "",
    }


def glossary_row(term_en, term_ru="", status="APPROVED"):
    return {
        "term_en": term_en,
        "term_ru": term_ru,
        "status": status,
        "variants": "",
        "source": "",
        "notes": "",
        "wiki_url": "",
    }


def csv_bytes(fields, rows, has_bom=False):
    return ts._serialize_csv_bytes(fields, rows, has_bom)


def parse_rows(raw):
    parsed = ts._parse_csv_bytes(raw)
    return parsed["rows"] if parsed else None


def initial_data_files(items, *, abilities=None, stats=None, glossary=None, extra=None):
    files = {
        MISC: csv_bytes(ITEM_FIELDS, items),
        "items_by_category/ability_names.csv": csv_bytes(
            ABILITY_FIELDS, abilities or [ability_row("Absorption", "Поглощение"), ability_row("Anger", "")]
        ),
        "items_by_category/SkyBlock_stats.csv": csv_bytes(
            STATS_FIELDS, stats or [stats_row("Combat", "Strength", "Сила"), stats_row("Combat", "Crit Chance", "")]
        ),
        "glossary_draft.csv": csv_bytes(
            GLOSSARY_FIELDS, glossary or [glossary_row("Mithril", "Мифрил"), glossary_row("Brass", "")]
        ),
        "manifest.json": '{"format_version": 1, "data_version": 1}\n',
        "README.md": "# SkyTranslate-data\n",
    }
    if extra:
        files.update(extra)
    return files


def write_files(root: Path, files: dict[str, bytes | str]) -> None:
    for rel, data in files.items():
        path = root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data if isinstance(data, bytes) else data.encode("utf-8"))


def run_git(args, cwd=None, check=True):
    result = subprocess.run(["git"] + [str(a) for a in args], cwd=cwd, capture_output=True)
    if check and result.returncode != 0:
        raise AssertionError(
            f"git {' '.join(str(a) for a in args)} failed: {result.stderr.decode('utf-8', 'replace')}"
        )
    return result


def git_text(args, cwd=None):
    return run_git(args, cwd=cwd).stdout.decode("utf-8", "replace").strip()


def git_init_repo(path: Path, files: dict[str, bytes | str], *, branch: str = "main") -> None:
    path.mkdir(parents=True, exist_ok=True)
    run_git(["init", "-q", "-b", branch], cwd=path)
    run_git(["config", "user.email", "test@example.com"], cwd=path)
    run_git(["config", "user.name", "Test"], cwd=path)
    write_files(path, files)
    run_git(["add", "-A"], cwd=path)
    run_git(["commit", "-qm", "init"], cwd=path)


def git_show_bare(bare: Path, ref: str, rel: str) -> bytes:
    result = run_git(["--git-dir", str(bare), "show", f"{ref}:{rel}"], check=False)
    if result.returncode != 0:
        raise AssertionError(f"no {ref}:{rel} in {bare}: {result.stderr.decode('utf-8', 'replace')}")
    return result.stdout


def merge_rows(base_rows, local_rows, remote_rows, *, fields=ITEM_FIELDS, rel=MISC):
    """Merge one file. Pass None to mean the file is absent on that side."""
    base_files = {rel: csv_bytes(fields, base_rows)} if base_rows is not None else {}
    local_files = {rel: csv_bytes(fields, local_rows)} if local_rows is not None else {}
    remote_files = {rel: csv_bytes(fields, remote_rows)} if remote_rows is not None else {}
    merged = ts.merge_managed_files(base_files, local_files, remote_files)
    parsed = ts._parse_csv_bytes(merged["result"][rel]) if rel in merged["result"] else None
    return merged, parsed


class DataRepoFixture:
    """Temporary data dir + local bare remote + cloned data-repo."""

    def __init__(self, tmp: Path, items=None, *, files=None):
        self.tmp = tmp
        self.seed = tmp / "seed"
        self.bare = tmp / "data.git"
        self.repo = tmp / "data-repo"
        self.data = tmp / "data"
        self.cat = self.data / "items_by_category"
        self.glossary = self.data / "glossary_draft.csv"
        self._remote_clones = 0
        base_items = items if items is not None else [
            item_row("A", "Apple"),
            item_row("B", "Banana", "Банан", "APPROVED"),
            item_row("C", "Cherry"),
        ]
        self.base_files = initial_data_files(base_items)
        if files:
            self.base_files.update(files)
        git_init_repo(self.seed, self.base_files)
        run_git(["clone", "-q", "--bare", str(self.seed), str(self.bare)])
        run_git(["clone", "-q", str(self.bare), str(self.repo)])
        write_files(
            self.data,
            {
                rel: raw
                for rel, raw in self.base_files.items()
                if rel.startswith("items_by_category/") or rel == "glossary_draft.csv"
            },
        )

    def local_rows(self, rel=MISC, fields=ITEM_FIELDS):
        return parse_rows((self.data / rel).read_bytes()) if (self.data / rel).is_file() else None

    def set_local_items(self, rows, rel=MISC, fields=ITEM_FIELDS):
        write_files(self.data, {rel: csv_bytes(fields, rows)})

    def remote_commit(self, files: dict[str, bytes | str], message="remote change"):
        self._remote_clones += 1
        other = self.tmp / f"other-{self._remote_clones}"
        run_git(["clone", "-q", str(self.bare), str(other)])
        run_git(["config", "user.email", "other@example.com"], cwd=other)
        run_git(["config", "user.name", "Other"], cwd=other)
        write_files(other, files)
        run_git(["add", "-A"], cwd=other)
        run_git(["commit", "-qm", message], cwd=other)
        run_git(["push", "-q", "origin", "main"], cwd=other)
        return other

    def bare_ref(self, ref="main"):
        return git_text(["--git-dir", str(self.bare), "rev-parse", ref])

    def bare_rows(self, rel=MISC, ref="main", fields=ITEM_FIELDS):
        return parse_rows(git_show_bare(self.bare, ref, rel))

    def bare_branches(self):
        out = git_text(["--git-dir", str(self.bare), "branch", "--format=%(refname:short)"])
        return sorted(line.strip() for line in out.splitlines() if line.strip())

    def bare_head_message(self, ref="main"):
        return git_text(["--git-dir", str(self.bare), "log", "-1", "--format=%B", ref])

    def studio(self, **kwargs):
        params = dict(
            category_dir=self.cat,
            glossary_path=self.glossary,
            data_repo=self.repo,
            repo="test/data",
            branch="main",
            token="test-token",
            git_askpass=str(self.tmp / "no-askpass.sh"),
        )
        params.update(kwargs)
        return ts.GitHubSync(**params)


class CodeRepoFixture:
    """Temporary code repo with bare remote and a local clone (for Studio PR)."""

    def __init__(self, tmp: Path):
        self.tmp = tmp
        self.seed = tmp / "code-seed"
        self.bare = tmp / "code.git"
        self.local = tmp / "code-local"
        self.base_files = {
            "tools/translate_studio.py": "# old studio py\n",
            "tools/translate_studio.html": "<!-- old studio html -->\n",
            "tools/publish_data.py": "# publish data stays\n",
            "tools/test_translate_studio_git.py": "# old tests\n",
            "README.md": "# SkyTranslate\n",
        }
        git_init_repo(self.seed, self.base_files)
        run_git(["clone", "-q", "--bare", str(self.seed), str(self.bare)])
        run_git(["clone", "-q", str(self.bare), str(self.local)])
        run_git(["config", "user.email", "studio@example.com"], cwd=self.local)
        run_git(["config", "user.name", "Studio Test"], cwd=self.local)

    def modify(self):
        write_files(
            self.local,
            {
                "tools/translate_studio.py": "# new studio py with GitHub sync\n",
                "tools/translate_studio.html": "<!-- new studio html with buttons -->\n",
                "tools/test_translate_studio_git.py": "# new tests\n",
                "README.md": "# local readme change that must NOT be in Studio PR\n",
            },
        )

    def bare_ref(self, ref="main"):
        return git_text(["--git-dir", str(self.bare), "rev-parse", ref])

    def bare_branches(self):
        out = git_text(["--git-dir", str(self.bare), "branch", "--format=%(refname:short)"])
        return sorted(line.strip() for line in out.splitlines() if line.strip())

    def bare_show(self, ref, rel):
        return git_show_bare(self.bare, ref, rel).decode("utf-8")


class MockAPI:
    def __init__(self, response=(201, {"html_url": "https://github.com/test/data/pull/42", "number": 42})):
        self.calls = []
        self.response = response

    def __call__(self, method, url, token, body):
        payload = None
        if body:
            payload = json.loads(body.decode("utf-8"))
        self.calls.append({"method": method, "url": url, "token": token, "payload": payload})
        return self.response


# ---------------------------------------------------------------------------
# 1. 3-way merge rules
# ---------------------------------------------------------------------------


class MergeLogicTests(unittest.TestCase):
    def test_remote_unchanged_local_edit_is_pushed(self):
        base = [item_row("A", "Apple"), item_row("B", "Banana", "Банан", "APPROVED")]
        local = [item_row("A", "Apple", "Яблоко", "TRANSLATED"), item_row("B", "Banana", "Банан", "APPROVED")]
        merged, parsed = merge_rows(base, local, base)
        self.assertFalse(merged["needs_merge"])
        self.assertFalse(merged["remote_changed"])
        self.assertTrue(merged["local_changed"])
        self.assertTrue(merged["has_changes"])
        self.assertEqual(merged["files_to_push"], [MISC])
        self.assertEqual(merged["files"][0]["status"], "local")
        self.assertEqual(parsed["rows"][0]["ru_name"], "Яблоко")
        self.assertEqual(parsed["rows"][0]["name_status"], "TRANSLATED")
        self.assertEqual(merged["conflicts"], [])
        self.assertEqual(merged["summary"]["cells_local_applied"], 2)
        self.assertEqual(merged["summary"]["conflicts_taken_remote"], 0)

    def test_remote_change_in_other_row_keeps_both_edits(self):
        base = [item_row("A", "Apple"), item_row("C", "Cherry")]
        local = [item_row("A", "Apple", "Яблоко", "TRANSLATED"), item_row("C", "Cherry")]
        remote = [item_row("A", "Apple"), item_row("C", "Cherry", "Вишня", "TRANSLATED")]
        merged, parsed = merge_rows(base, local, remote)
        self.assertTrue(merged["needs_merge"])
        self.assertTrue(merged["has_changes"])
        self.assertEqual(parsed["rows"][0]["ru_name"], "Яблоко")
        self.assertEqual(parsed["rows"][1]["ru_name"], "Вишня")
        self.assertEqual(merged["conflicts"], [])
        self.assertEqual(merged["summary"]["cells_local_applied"], 2)
        self.assertEqual(merged["summary"]["cells_remote_applied"], 2)
        self.assertEqual(merged["summary"]["conflicts_saved_local"], 0)
        self.assertEqual(merged["summary"]["conflicts_taken_remote"], 0)

    def test_conflict_remote_translation_wins_name_and_lore(self):
        base = [item_row("A", "Apple")]
        local = [item_row("A", "Apple", "Яблоко", "TRANSLATED", "мой лор", "TRANSLATED")]
        remote = [item_row("A", "Apple", "Яблоко ГХ", "APPROVED", "лор с ГХ", "TRANSLATED")]
        merged, parsed = merge_rows(base, local, remote)
        row = parsed["rows"][0]
        self.assertEqual(row["ru_name"], "Яблоко ГХ", "непустой перевод имени на GitHub должен победить")
        self.assertEqual(row["ru_lore"], "лор с ГХ", "непустой перевод лора на GitHub должен победить")
        self.assertEqual(row["name_status"], "TRANSLATED", "непереводное поле: сохраняется локальная правка")
        self.assertEqual(row["lore_status"], "TRANSLATED")
        resolutions = {(c["field"], c["resolution"], c["reason"]) for c in merged["conflicts"]}
        self.assertIn(("ru_name", "remote", "remote_translation_priority"), resolutions)
        self.assertIn(("ru_lore", "remote", "remote_translation_priority"), resolutions)
        self.assertIn(("name_status", "local", "local_edit_preserved"), resolutions)
        self.assertEqual(merged["summary"]["conflicts_taken_remote"], 2)
        self.assertEqual(merged["summary"]["conflicts_saved_local"], 1)

    def test_empty_remote_translation_does_not_override_local_edit(self):
        # Оба изменили ru_name: пользователь написал перевод, на GitHub поле очищено -> побеждает локальная правка.
        base = [item_row("A", "Apple", "Старое", "APPROVED", "Старый лор", "APPROVED")]
        local = [item_row("A", "Apple", "Новое", "TRANSLATED", "Новый лор", "TRANSLATED")]
        remote = [item_row("A", "Apple", "", "TRANSLATED", "", "TRANSLATED")]
        merged, parsed = merge_rows(base, local, remote)
        row = parsed["rows"][0]
        self.assertEqual(row["ru_name"], "Новое")
        self.assertEqual(row["ru_lore"], "Новый лор")
        for conflict in merged["conflicts"]:
            self.assertEqual(conflict["resolution"], "local")
            self.assertEqual(conflict["reason"], "local_edit_preserved")
        self.assertEqual(merged["summary"]["conflicts_taken_remote"], 0)

    def test_remote_new_translation_wins_even_when_local_clears_field(self):
        base = [item_row("A", "Apple", "Старое")]
        local = [item_row("A", "Apple", "")]
        remote = [item_row("A", "Apple", "Новое ГХ")]
        merged, parsed = merge_rows(base, local, remote)
        self.assertEqual(parsed["rows"][0]["ru_name"], "Новое ГХ")
        self.assertEqual(merged["conflicts"][0]["resolution"], "remote")

    def test_local_clear_preserved_when_remote_unchanged(self):
        base = [item_row("A", "Apple", "Старое", "APPROVED")]
        local = [item_row("A", "Apple", "", "TODO")]
        merged, parsed = merge_rows(base, local, base)
        self.assertEqual(parsed["rows"][0]["ru_name"], "")
        self.assertEqual(parsed["rows"][0]["name_status"], "TODO")
        self.assertEqual(merged["files"][0]["status"], "local")
        self.assertEqual(merged["conflicts"], [])

    def test_remote_only_change_is_taken(self):
        base = [item_row("A", "Apple")]
        local = base
        remote = [item_row("A", "Apple", "Яблоко", "TRANSLATED")]
        merged, parsed = merge_rows(base, local, remote)
        self.assertTrue(merged["needs_merge"])
        self.assertTrue(merged["remote_changed"])
        self.assertFalse(merged["local_changed"])
        self.assertFalse(merged["has_changes"], "remote-only изменения не требуют нового коммита")
        self.assertEqual(parsed["rows"][0]["ru_name"], "Яблоко")
        self.assertEqual(merged["files"][0]["status"], "remote")
        self.assertEqual(merged["summary"]["cells_remote_applied"], 2)

    def test_rows_added_and_deleted(self):
        base = [item_row("A", "Apple"), item_row("B", "Banana", "Банан", "APPROVED")]

        # Локально добавлена D, на GitHub добавлена E -> обе сохраняются, порядок GitHub + локальные.
        local = base + [item_row("D", "Date", "Финик", "TRANSLATED")]
        remote = base + [item_row("E", "Elder", "Бузина", "TRANSLATED")]
        merged, parsed = merge_rows(base, local, remote)
        self.assertEqual([r["id"] for r in parsed["rows"]], ["A", "B", "E", "D"])
        self.assertEqual(merged["rows"]["added_local"], [{"file": MISC, "row": "D"}])
        self.assertEqual(merged["rows"]["added_remote"], [{"file": MISC, "row": "E"}])
        self.assertTrue(merged["needs_merge"])

        # Локальное удаление B при неизменном remote -> B удаляется.
        merged, parsed = merge_rows(base, [item_row("A", "Apple")], base)
        self.assertEqual([r["id"] for r in parsed["rows"]], ["A"])
        self.assertEqual(merged["rows"]["deleted_local"], [{"file": MISC, "row": "B"}])
        self.assertTrue(merged["has_changes"])

        # Удаление на GitHub при неизменной локальной строке -> принимается, коммит не нужен.
        merged, parsed = merge_rows(base, base, [item_row("A", "Apple")])
        self.assertEqual([r["id"] for r in parsed["rows"]], ["A"])
        self.assertEqual(merged["rows"]["deleted_remote"], [{"file": MISC, "row": "B"}])
        self.assertFalse(merged["has_changes"])
        self.assertFalse(merged["local_changed"])
        self.assertTrue(merged["remote_changed"])

    def test_remote_delete_keeps_locally_edited_row(self):
        base = [item_row("A", "Apple"), item_row("B", "Banana", "Банан", "APPROVED", "старый лор", "TRANSLATED")]
        local = [
            item_row("A", "Apple"),
            item_row("B", "Banana", "Банан", "APPROVED", "мой новый лор", "TRANSLATED"),
        ]
        remote = [item_row("A", "Apple")]
        merged, parsed = merge_rows(base, local, remote)
        self.assertEqual([r["id"] for r in parsed["rows"]], ["A", "B"])
        self.assertEqual(parsed["rows"][1]["ru_lore"], "мой новый лор")
        self.assertEqual(merged["rows"]["kept_local_on_remote_delete"], [{"file": MISC, "row": "B"}])
        self.assertTrue(any("сохранена локальная версия" in note for note in merged["warnings"]))
        self.assertTrue(merged["has_changes"])

    def test_local_delete_loses_to_remote_new_translation(self):
        base = [item_row("A", "Apple"), item_row("B", "Banana")]
        local = [item_row("A", "Apple")]
        remote = [item_row("A", "Apple"), item_row("B", "Banana", "Банан", "TRANSLATED")]
        merged, parsed = merge_rows(base, local, remote)
        self.assertEqual([r["id"] for r in parsed["rows"]], ["A", "B"])
        self.assertEqual(parsed["rows"][1]["ru_name"], "Банан")
        self.assertEqual(merged["rows"]["kept_remote_on_local_delete"], [{"file": MISC, "row": "B"}])
        conflict = next(c for c in merged["conflicts"] if c["field"] == "ru_name")
        self.assertEqual(conflict["resolution"], "remote")
        self.assertEqual(conflict["reason"], "remote_translation_priority_on_local_delete")
        self.assertFalse(merged["has_changes"], "результат совпал с GitHub — пушить нечего")
        self.assertTrue(merged["needs_merge"])

    def test_local_delete_of_row_without_new_remote_translation_is_honoured(self):
        base = [item_row("A", "Apple"), item_row("B", "Banana", "Банан", "APPROVED")]
        local = [item_row("A", "Apple")]
        remote = [item_row("A", "Apple"), item_row("B", "Banana", "Банан", "REVIEW")]
        merged, parsed = merge_rows(base, local, remote)
        self.assertEqual([r["id"] for r in parsed["rows"]], ["A"])
        self.assertEqual(merged["rows"]["deleted_local"], [{"file": MISC, "row": "B"}])
        self.assertEqual(merged["rows"]["kept_remote_on_local_delete"], [])
        self.assertTrue(merged["has_changes"])

    def test_both_added_rows_conflict_policy(self):
        base = [item_row("A", "Apple")]
        local = base + [item_row("F", "Fig", "Финик", "TODO")]
        remote = base + [item_row("F", "Fig", "Финик ГХ", "TRANSLATED")]
        merged, parsed = merge_rows(base, local, remote)
        rows = {r["id"]: r for r in parsed["rows"]}
        self.assertEqual(rows["F"]["ru_name"], "Финик ГХ")
        self.assertEqual(rows["F"]["name_status"], "TODO", "непереводное поле: локальная правка сохраняется")
        self.assertEqual(merged["rows"]["merged_both_added"], [{"file": MISC, "row": "F"}])
        self.assertEqual(merged["summary"]["conflicts_saved_local"], 1)
        self.assertEqual(merged["summary"]["conflicts_taken_remote"], 1)

        # Одинаковая новая строка с двух сторон -> одна строка, без конфликтов.
        same = base + [item_row("F", "Fig", "Инжир", "TRANSLATED")]
        merged2, parsed2 = merge_rows(base, same, same)
        self.assertEqual(len(parsed2["rows"]), 2)
        self.assertEqual(merged2["conflicts"], [])

    def test_abilities_use_name_en_key_and_remote_priority(self):
        base = [ability_row("Absorption", "Поглощение"), ability_row("Anger", "")]
        local = [ability_row("Absorption", "Поглощение (лок)"), ability_row("Anger", "Гнев")]
        remote = [ability_row("Absorption", "Поглощение ГХ"), ability_row("Anger", "")]
        merged, parsed = merge_rows(base, local, remote, fields=ABILITY_FIELDS, rel="items_by_category/ability_names.csv")
        rows = {r["name_en"]: r["ru_name"] for r in parsed["rows"]}
        self.assertEqual(rows["Absorption"], "Поглощение ГХ")
        self.assertEqual(rows["Anger"], "Гнев")
        self.assertEqual(merged["summary"]["conflicts_taken_remote"], 1)

    def test_ability_rename_is_preserved_and_remote_translation_saved(self):
        base = [ability_row("Absorption", "")]
        local = [ability_row("Absorb", "Поглощение")]
        remote = [ability_row("Absorption", "Поглощение ГХ")]
        merged, parsed = merge_rows(base, local, remote, fields=ABILITY_FIELDS, rel="items_by_category/ability_names.csv")
        rows = {r["name_en"]: r["ru_name"] for r in parsed["rows"]}
        self.assertIn("Absorb", rows)
        self.assertIn("Absorption", rows, "перевод старой строки с GitHub не теряется при локальном переименовании")
        self.assertEqual(rows["Absorption"], "Поглощение ГХ")
        self.assertEqual(rows["Absorb"], "Поглощение")
        self.assertEqual(merged["rows"]["added_local"], [{"file": "items_by_category/ability_names.csv", "row": "Absorb"}])
        self.assertEqual(
            merged["rows"]["kept_remote_on_local_delete"], [{"file": "items_by_category/ability_names.csv", "row": "Absorption"}]
        )

    def test_stats_and_glossary_merge_keys(self):
        stats_rel = "items_by_category/SkyBlock_stats.csv"
        base = [stats_row("Combat", "Strength", "Сила"), stats_row("Combat", "Crit Chance", "")]
        local = [stats_row("Combat", "Strength", "Сила (лок)"), stats_row("Combat", "Crit Chance", "Шанс крита")]
        remote = [stats_row("Combat", "Strength", "Сила ГХ"), stats_row("Combat", "Crit Chance", "")]
        merged, parsed = merge_rows(base, local, remote, fields=STATS_FIELDS, rel=stats_rel)
        rows = {(r["category"], r["english"]): r["russian"] for r in parsed["rows"]}
        self.assertEqual(rows[("Combat", "Strength")], "Сила ГХ", "russian — поле перевода, приоритет GitHub")
        self.assertEqual(rows[("Combat", "Crit Chance")], "Шанс крита")

        base_g = [glossary_row("Mithril", "Мифрил"), glossary_row("Brass", "")]
        local_g = [glossary_row("Mithril", "Мифрил лок"), glossary_row("Brass", "Латунь")]
        remote_g = [glossary_row("Mithril", "Мифрил ГХ"), glossary_row("Brass", "")]
        merged_g, parsed_g = merge_rows(base_g, local_g, remote_g, fields=GLOSSARY_FIELDS, rel="glossary_draft.csv")
        rows_g = {r["term_en"]: r["term_ru"] for r in parsed_g["rows"]}
        self.assertEqual(rows_g["Mithril"], "Мифрил ГХ")
        self.assertEqual(rows_g["Brass"], "Латунь")

    def test_file_level_add_and_delete_policies(self):
        base_rows = [item_row("A", "Apple")]
        base_files = {MISC: csv_bytes(ITEM_FIELDS, base_rows)}
        new_local = csv_bytes(ITEM_FIELDS, [item_row("N", "New", "Новое", "TRANSLATED")])
        new_remote = csv_bytes(ITEM_FIELDS, [item_row("R", "Remote", "С ГХ", "TRANSLATED")])

        # Локально добавленный файл -> добавляется.
        merged = ts.merge_managed_files(base_files, {**base_files, "items_by_category/new.csv": new_local}, base_files)
        self.assertIn("items_by_category/new.csv", merged["result"])
        self.assertIn("items_by_category/new.csv", merged["files_to_push"])
        self.assertTrue(merged["has_changes"])

        # Файл, добавленный на GitHub -> сохраняется в результате, но не пушится обратно.
        merged = ts.merge_managed_files(base_files, base_files, {**base_files, "items_by_category/remote.csv": new_remote})
        self.assertIn("items_by_category/remote.csv", merged["result"])
        self.assertNotIn("items_by_category/remote.csv", merged["files_to_push"])
        self.assertFalse(merged["has_changes"])
        self.assertIn("items_by_category/remote.csv", merged["remote_changed_files"])

        # Локально удалён неизменённый файл -> удаляется и на GitHub.
        merged = ts.merge_managed_files(base_files, {MISC: base_files[MISC]}, base_files)
        self.assertNotIn("items_by_category/extra.csv", merged["result"])
        self.assertNotIn("items_by_category/extra.csv", merged["files_to_push"])
        extra_base = {**base_files, "items_by_category/extra.csv": csv_bytes(ITEM_FIELDS, [item_row("X", "Extra")])}
        merged = ts.merge_managed_files(extra_base, {MISC: extra_base[MISC]}, extra_base)
        self.assertNotIn("items_by_category/extra.csv", merged["result"])
        self.assertEqual(merged["files"][-1]["status"], "deleted_local")
        self.assertIn("items_by_category/extra.csv", merged["files_to_push"])

        # Файл удалён на GitHub, локально не менялся -> принимаем удаление.
        merged = ts.merge_managed_files(extra_base, extra_base, {MISC: extra_base[MISC]})
        self.assertNotIn("items_by_category/extra.csv", merged["result"])
        self.assertFalse(merged["has_changes"])
        self.assertTrue(merged["remote_changed"])

        # Файл удалён на GitHub, но локально изменён -> сохраняется локальная версия.
        local_extra = csv_bytes(ITEM_FIELDS, [item_row("X", "Extra", "Лок", "TRANSLATED")])
        merged = ts.merge_managed_files(extra_base, {**extra_base, "items_by_category/extra.csv": local_extra}, {MISC: extra_base[MISC]})
        self.assertIn("items_by_category/extra.csv", merged["result"])
        self.assertEqual([r["id"] for r in parse_rows(merged["result"]["items_by_category/extra.csv"])], ["X"])
        self.assertEqual(merged["files"][-1]["status"], "local_kept_remote_delete")
        self.assertIn("items_by_category/extra.csv", merged["files_to_push"])

        # Файл удалён локально, но изменён на GitHub -> остаётся версия GitHub.
        remote_extra = csv_bytes(ITEM_FIELDS, [item_row("X", "Extra", "ГХ", "TRANSLATED")])
        merged = ts.merge_managed_files(extra_base, {MISC: extra_base[MISC]}, {**extra_base, "items_by_category/extra.csv": remote_extra})
        self.assertIn("items_by_category/extra.csv", merged["result"])
        self.assertEqual(merged["files"][-1]["status"], "remote_kept_local_delete")
        self.assertFalse(merged["has_changes"])
        self.assertEqual(parse_rows(merged["result"]["items_by_category/extra.csv"])[0]["ru_name"], "ГХ")

    def test_empty_base_both_added_remote_translation_wins(self):
        base = {MISC: csv_bytes(ITEM_FIELDS, [])}
        local = {MISC: csv_bytes(ITEM_FIELDS, [item_row("A", "Apple", "Локальный перевод", "TRANSLATED")])}
        remote = {MISC: csv_bytes(ITEM_FIELDS, [item_row("A", "Apple", "Перевод с GitHub", "TODO")])}
        merged = ts.merge_managed_files(base, local, remote)
        row = parse_rows(merged["result"][MISC])[0]
        self.assertEqual(row["ru_name"], "Перевод с GitHub")
        self.assertEqual(row["name_status"], "TRANSLATED", "непереводное поле: локальная правка сохранена")
        self.assertIn("A", merged["rows"]["merged_both_added"][0]["row"])

    def test_bom_is_preserved_and_roundtrip_is_stable(self):
        fields = ITEM_FIELDS
        raw = csv_bytes(fields, [item_row("A", "Apple", "Яблоко", "TRANSLATED")], has_bom=True)
        parsed = ts._parse_csv_bytes(raw)
        self.assertTrue(parsed["has_bom"])
        again = ts._serialize_csv_bytes(parsed["fieldnames"], parsed["rows"], parsed["has_bom"])
        self.assertEqual(again, raw)
        # Локальная правка при неизменном remote сохраняет BOM локальной стороны.
        base = {MISC: csv_bytes(fields, [item_row("A", "Apple")], has_bom=True)}
        local = {MISC: csv_bytes(fields, [item_row("A", "Apple", "Яблоко", "TRANSLATED")], has_bom=True)}
        merged = ts.merge_managed_files(base, local, base)
        self.assertTrue(merged["result"][MISC].startswith(b"\xef\xbb\xbf"))
        self.assertEqual(parse_rows(merged["result"][MISC])[0]["ru_name"], "Яблоко")

    def test_public_report_is_json_serializable_and_trimmed(self):
        base = [item_row("A", "Apple", "", "TODO", "", "TODO")]
        local = [item_row("A", "Apple", "Яблоко", "TRANSLATED", "лор", "TRANSLATED")]
        remote = [item_row("A", "Apple", "Яблоко ГХ", "TRANSLATED", "лор ГХ", "TRANSLATED")]
        merged, _ = merge_rows(base, local, remote)
        public = ts.public_merge_report(merged)
        encoded = json.dumps(public, ensure_ascii=False)
        self.assertIn("items_by_category/misc.csv", encoded)
        self.assertIn("summary", public)
        self.assertEqual(public["summary"]["conflicts_taken_remote"], 2)


# ---------------------------------------------------------------------------
# 2. Push against a local bare remote
# ---------------------------------------------------------------------------


class PushTests(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="st-push-"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        self.fixture = DataRepoFixture(self.tmp)

    def read_local(self, rel=MISC):
        return (self.fixture.data / rel).read_bytes()

    def test_push_local_changes_to_bare_remote(self):
        fixture = self.fixture
        fixture.set_local_items([item_row("A", "Apple", "Яблоко", "TRANSLATED"), item_row("B", "Banana", "Банан", "APPROVED"), item_row("C", "Cherry")])
        gh = fixture.studio()
        head_before = fixture.bare_ref()

        preview = gh.push_data(dry_run=True)
        self.assertTrue(preview["dry_run"])
        self.assertFalse(preview["needs_merge"])
        self.assertFalse(preview["remote_changed"])
        self.assertTrue(preview["local_changed"])
        self.assertTrue(preview["has_changes"])
        self.assertEqual(preview["files_to_push"], [MISC])
        self.assertEqual(preview["base_source"], "git-head")
        self.assertTrue(preview["token_available"])
        self.assertFalse(preview["token_required"])
        # dry-run ничего не меняет.
        self.assertEqual(fixture.bare_ref(), head_before)
        self.assertFalse((fixture.data / ".studio_sync").exists())
        self.assertFalse((fixture.data / "backups").exists())

        result = gh.push_data()
        self.assertTrue(result["pushed"])
        self.assertFalse(result["needs_merge"])
        self.assertFalse(result["merge_warning"])
        self.assertIsNone(result["backup_dir"])
        self.assertEqual(result["local_written"], [])
        self.assertEqual(result["local_deleted"], [])
        self.assertTrue(result["local_synced"])
        self.assertEqual(result["repo"], "test/data")
        self.assertEqual(result["branch"], "main")
        self.assertTrue(result["commit_url"].startswith("https://github.com/test/data/commit/"))
        self.assertEqual(fixture.bare_ref(), result["commit"])
        self.assertEqual(fixture.bare_rows()[0]["ru_name"], "Яблоко")
        self.assertIn("Studio", fixture.bare_head_message())
        # Локальный data-репозиторий подтянут fast-forward'ом.
        self.assertEqual(git_text(["rev-parse", "HEAD"], cwd=fixture.repo), result["commit"])
        # base-снимок сохранён.
        state = json.loads((fixture.data / ".studio_sync" / "state.json").read_text(encoding="utf-8"))
        self.assertEqual(state["last_push_sha"], result["commit"])
        self.assertEqual(state["repo"], "test/data")
        self.assertEqual(state["branch"], "main")
        self.assertTrue((fixture.data / ".studio_sync" / "base" / "items_by_category" / "misc.csv").is_file())
        # worktree не осталось.
        self.assertNotIn("wt", git_text(["worktree", "list"], cwd=fixture.repo))

        second = gh.push_data()
        self.assertFalse(second["pushed"])
        self.assertFalse(second["has_changes"])
        self.assertFalse(second["needs_merge"])
        self.assertIsNone(second["commit"])
        self.assertIn("Нет изменений", second["message"])
        self.assertEqual(fixture.bare_ref(), result["commit"])

    def test_push_merges_remote_changes_warns_and_backs_up(self):
        fixture = self.fixture
        local_rows = [
            item_row("A", "Apple", "Яблоко", "TRANSLATED"),
            item_row("B", "Banana", "Банан", "APPROVED"),
            item_row("C", "Cherry"),
            item_row("D", "Date", "Финик", "TRANSLATED"),
        ]
        remote_rows = [
            item_row("A", "Apple", "Яблоко ГХ", "APPROVED"),
            item_row("B", "Banana", "Банан", "APPROVED"),
            item_row("C", "Cherry", "Вишня", "TRANSLATED"),
            item_row("E", "Elder", "Бузина", "TRANSLATED"),
        ]
        fixture.set_local_items(local_rows)
        fixture.remote_commit({MISC: csv_bytes(ITEM_FIELDS, remote_rows)})
        gh = fixture.studio()
        head_before = fixture.bare_ref()
        local_before = self.read_local()

        preview = gh.push_data(dry_run=True)
        self.assertTrue(preview["needs_merge"])
        self.assertTrue(preview["merge_warning"])
        self.assertTrue(preview["remote_changed"])
        self.assertTrue(preview["local_changed"])
        self.assertTrue(preview["has_changes"])
        self.assertEqual(preview["base_source"], "git-merge-base")
        self.assertIn(MISC, preview["remote_changed_files"])
        self.assertEqual(preview["files_to_push"], [MISC])
        # dry-run не мутирует ни remote, ни локальные файлы, ни backup/state.
        self.assertEqual(fixture.bare_ref(), head_before)
        self.assertEqual(self.read_local(), local_before)
        self.assertFalse((fixture.data / "backups").exists())
        self.assertFalse((fixture.data / ".studio_sync").exists())

        result = gh.push_data()
        self.assertTrue(result["pushed"])
        self.assertTrue(result["needs_merge"])
        self.assertTrue(result["merge_warning"])
        self.assertTrue(result["local_synced"])
        self.assertIsNotNone(result["backup_dir"])
        backup = Path(result["backup_dir"])
        self.assertTrue((backup / "files" / "items_by_category" / "misc.csv").is_file())
        self.assertTrue((backup / "report.json").is_file())
        backup_rows = parse_rows((backup / "files" / "items_by_category" / "misc.csv").read_bytes())
        self.assertEqual([r["id"] for r in backup_rows], ["A", "B", "C", "D"], "backup содержит локальные файлы до merge")
        report_json = json.loads((backup / "report.json").read_text(encoding="utf-8"))
        self.assertTrue(report_json["summary"]["conflicts_taken_remote"] >= 1)

        remote_after = fixture.bare_rows()
        by_id = {r["id"]: r for r in remote_after}
        self.assertEqual([r["id"] for r in remote_after], ["A", "B", "C", "E", "D"])
        self.assertEqual(by_id["A"]["ru_name"], "Яблоко ГХ", "непустой перевод на GitHub победил")
        self.assertEqual(by_id["A"]["name_status"], "TRANSLATED", "непереводное поле: локальная правка сохранена")
        self.assertEqual(by_id["C"]["ru_name"], "Вишня")
        self.assertEqual(by_id["E"]["ru_name"], "Бузина")
        self.assertEqual(by_id["D"]["ru_name"], "Финик")
        self.assertEqual(fixture.bare_ref(), result["commit"])
        self.assertIn("объединены", result["message"])
        self.assertIn("взято с GitHub", result["message"])

        # Локальные файлы синхронизированы с объединённым результатом.
        local_after = fixture.local_rows()
        self.assertEqual([r["id"] for r in local_after], ["A", "B", "C", "E", "D"])
        self.assertEqual(local_after[0]["ru_name"], "Яблоко ГХ")
        self.assertEqual(local_after[-1]["ru_name"], "Финик")
        self.assertIn(MISC, result["local_written"])
        self.assertEqual(git_text(["rev-parse", "HEAD"], cwd=fixture.repo), result["commit"])

        # base-снимок = объединённый результат; повторный push чистый.
        state = json.loads((fixture.data / ".studio_sync" / "state.json").read_text(encoding="utf-8"))
        self.assertEqual(state["last_push_sha"], result["commit"])
        snapshot_rows = parse_rows((fixture.data / ".studio_sync" / "base" / "items_by_category" / "misc.csv").read_bytes())
        self.assertEqual([r["id"] for r in snapshot_rows], ["A", "B", "C", "E", "D"])
        second = gh.push_data(dry_run=True)
        self.assertEqual(second["base_source"], "snapshot")
        self.assertFalse(second["needs_merge"])
        self.assertFalse(second["has_changes"])
        self.assertFalse(second["local_changed"])

    def test_push_remote_only_changes_syncs_local_without_commit(self):
        fixture = self.fixture
        remote_rows = [
            item_row("A", "Apple"),
            item_row("B", "Banana", "Банан", "APPROVED"),
            item_row("C", "Cherry", "Вишня", "TRANSLATED"),
        ]
        fixture.remote_commit({MISC: csv_bytes(ITEM_FIELDS, remote_rows)})
        gh = fixture.studio()
        head_before = fixture.bare_ref()
        local_before = self.read_local()

        preview = gh.push_data(dry_run=True)
        self.assertTrue(preview["needs_merge"])
        self.assertTrue(preview["remote_changed"])
        self.assertFalse(preview["local_changed"])
        self.assertFalse(preview["has_changes"], "нечего коммитить — только синхронизация")

        result = gh.push_data()
        self.assertFalse(result["pushed"])
        self.assertIsNone(result["commit"])
        self.assertTrue(result["needs_merge"])
        self.assertTrue(result["local_synced"])
        self.assertEqual(fixture.bare_ref(), head_before, "новый коммит не создавался")
        self.assertEqual(result["local_deleted"], [])
        self.assertIn(MISC, result["local_written"])
        self.assertEqual(fixture.local_rows()[2]["ru_name"], "Вишня")
        self.assertNotEqual(self.read_local(), local_before)
        self.assertIsNotNone(result["backup_dir"])
        backup_rows = parse_rows((Path(result["backup_dir"]) / "files" / "items_by_category" / "misc.csv").read_bytes())
        self.assertEqual(backup_rows[2]["ru_name"], "", "старая локальная версия сохранена в backup")
        self.assertIn("синхронизированы", result["message"])
        state = json.loads((fixture.data / ".studio_sync" / "state.json").read_text(encoding="utf-8"))
        self.assertEqual(state["last_push_sha"], head_before)

        second = gh.push_data()
        self.assertFalse(second["pushed"])
        self.assertFalse(second["needs_merge"])
        self.assertIsNone(second["backup_dir"], "при повторном запуске merge уже не требуется")

    def test_push_token_missing_fails_before_network_and_keeps_data(self):
        fixture = self.fixture
        fixture.set_local_items([item_row("A", "Apple", "Яблоко", "TRANSLATED"), item_row("B", "Banana", "Банан", "APPROVED"), item_row("C", "Cherry")])
        gh = fixture.studio(
            token="",
            data_remote_url="https://github.com/test/data.git",
            git_askpass=str(self.tmp / "missing-askpass.sh"),
        )
        local_before = self.read_local()
        head_before = fixture.bare_ref()
        with self.assertRaises(ts.GitHubError) as ctx:
            gh.push_data()
        self.assertEqual(ctx.exception.code, "token_missing")
        self.assertEqual(ctx.exception.http_status, 401)
        self.assertIn("Токен GitHub не найден", str(ctx.exception))
        self.assertEqual(self.read_local(), local_before)
        self.assertEqual(fixture.bare_ref(), head_before)
        self.assertFalse((fixture.data / "backups").exists())
        self.assertFalse((fixture.data / ".studio_sync").exists())

    def test_push_network_error_keeps_data_and_hides_token(self):
        fixture = self.fixture
        fixture.set_local_items([item_row("A", "Apple", "Яблоко", "TRANSLATED"), item_row("B", "Banana", "Банан", "APPROVED"), item_row("C", "Cherry")])
        secret = "ghp_1234567890abcdefSECRET"
        local_before = self.read_local()
        head_before = fixture.bare_ref()

        def failing_runner(cmd, cwd=None, env=None, input_bytes=None):
            if len(cmd) > 1 and cmd[1] in ("fetch", "ls-remote"):
                return ts.GitRun(128, b"", f"fatal: unable to access 'https://x-access-token:{secret}@github.com/test/data.git/': Could not resolve host: github.com".encode())
            return ts._default_git_runner(cmd, cwd=cwd, env=env, input_bytes=input_bytes)

        gh = fixture.studio(token=secret, data_remote_url="https://github.com/test/data.git", runner=failing_runner)
        with self.assertRaises(ts.GitHubError) as ctx:
            gh.push_data()
        self.assertEqual(ctx.exception.code, "git_fetch_failed")
        self.assertEqual(ctx.exception.http_status, 502)
        self.assertNotIn(secret, str(ctx.exception), "токен не должен попадать в текст ошибки")
        self.assertNotIn("ghp_1234567890", str(ctx.exception))
        self.assertIn("***", str(ctx.exception))
        self.assertEqual(self.read_local(), local_before)
        self.assertEqual(fixture.bare_ref(), head_before)
        self.assertFalse((fixture.data / "backups").exists())
        self.assertFalse((fixture.data / ".studio_sync").exists())

    def test_push_failure_after_commit_keeps_local_data_and_cleans_worktree(self):
        fixture = self.fixture
        fixture.set_local_items([item_row("A", "Apple", "Яблоко", "TRANSLATED"), item_row("B", "Banana", "Банан", "APPROVED"), item_row("C", "Cherry")])
        local_before = self.read_local()
        head_before = fixture.bare_ref()

        def failing_push_runner(cmd, cwd=None, env=None, input_bytes=None):
            if len(cmd) > 1 and cmd[1] == "push":
                return ts.GitRun(1, b"", b"error: failed to push some refs to 'origin' (rejected non-fast-forward)")
            return ts._default_git_runner(cmd, cwd=cwd, env=env, input_bytes=input_bytes)

        gh = fixture.studio(runner=failing_push_runner)
        with self.assertRaises(ts.GitHubError) as ctx:
            gh.push_data()
        self.assertEqual(ctx.exception.code, "git_push_failed")
        self.assertIn("non-fast-forward", str(ctx.exception))
        self.assertEqual(self.read_local(), local_before, "локальные файлы не тронуты при ошибке push")
        self.assertEqual(fixture.bare_ref(), head_before)
        self.assertFalse((fixture.data / "backups").exists())
        self.assertFalse((fixture.data / ".studio_sync").exists())
        self.assertNotIn("wt", git_text(["worktree", "list"], cwd=fixture.repo))
        self.assertFalse(list(self.tmp.glob("skytranslate-git-*")), "временный worktree удалён")

    def test_push_after_snapshot_merges_new_remote_changes(self):
        fixture = self.fixture
        # Первый push: локальный перевод A, remote не менялся -> создаётся base-снимок.
        fixture.set_local_items([item_row("A", "Apple", "Яблоко", "TRANSLATED"), item_row("B", "Banana", "Банан", "APPROVED"), item_row("C", "Cherry")])
        gh = fixture.studio()
        first = gh.push_data()
        self.assertTrue(first["pushed"])
        self.assertFalse(first["needs_merge"])
        # На GitHub появляется перевод A и C; локально меняем A иначе, лор C и лор B.
        fixture.remote_commit(
            {
                MISC: csv_bytes(
                    ITEM_FIELDS,
                    [
                        item_row("A", "Apple", "Яблоко ГХ", "APPROVED"),
                        item_row("B", "Banana", "Банан", "APPROVED"),
                        item_row("C", "Cherry", "Вишня", "TRANSLATED"),
                    ],
                )
            }
        )
        fixture.set_local_items(
            [
                item_row("A", "Apple", "Яблоко Лок", "TRANSLATED"),
                item_row("B", "Banana", "Банан", "APPROVED", "Лор банана", "TRANSLATED"),
                item_row("C", "Cherry", "", "TODO", "Мой лор вишни", "TRANSLATED"),
            ]
        )
        preview = gh.push_data(dry_run=True)
        self.assertEqual(preview["base_source"], "snapshot")
        self.assertTrue(preview["needs_merge"])
        self.assertTrue(preview["local_changed"])
        self.assertEqual(preview["files_to_push"], [MISC])

        result = gh.push_data()
        self.assertTrue(result["pushed"])
        self.assertTrue(result["needs_merge"])
        rows = {r["id"]: r for r in fixture.bare_rows()}
        self.assertEqual(rows["A"]["ru_name"], "Яблоко ГХ", "remote-перевод победил локальную правку после snapshot")
        self.assertEqual(rows["A"]["name_status"], "APPROVED", "remote изменил статус, локально он не менялся -> remote")
        self.assertEqual(rows["C"]["ru_name"], "Вишня")
        self.assertEqual(rows["C"]["ru_lore"], "Мой лор вишни")
        self.assertEqual(rows["C"]["lore_status"], "TRANSLATED")
        self.assertEqual(rows["B"]["ru_lore"], "Лор банана")
        conflict = next(c for c in result["report"]["conflicts"] if c["field"] == "ru_name")
        self.assertEqual(conflict["resolution"], "remote")
        self.assertEqual(conflict["row"], "A")
        # Следующий запуск: всё синхронизировано.
        clean = gh.push_data(dry_run=True)
        self.assertFalse(clean["needs_merge"])
        self.assertFalse(clean["has_changes"])

    def test_push_abilities_and_stats_merge(self):
        fixture = self.fixture
        ability_rel = "items_by_category/ability_names.csv"
        stats_rel = "items_by_category/SkyBlock_stats.csv"
        write_files(
            fixture.data,
            {
                ability_rel: csv_bytes(ABILITY_FIELDS, [ability_row("Absorption", "Поглощение (лок)"), ability_row("Anger", "Гнев")]),
                stats_rel: csv_bytes(STATS_FIELDS, [stats_row("Combat", "Strength", "Сила (лок)"), stats_row("Combat", "Crit Chance", "Шанс крита")]),
            },
        )
        fixture.remote_commit(
            {
                ability_rel: csv_bytes(ABILITY_FIELDS, [ability_row("Absorption", "Поглощение ГХ"), ability_row("Anger", "")]),
                stats_rel: csv_bytes(STATS_FIELDS, [stats_row("Combat", "Strength", "Сила ГХ"), stats_row("Combat", "Crit Chance", "")]),
            }
        )
        gh = fixture.studio()
        result = gh.push_data()
        self.assertTrue(result["pushed"])
        self.assertTrue(result["needs_merge"])
        abilities = {r["name_en"]: r["ru_name"] for r in fixture.bare_rows(ability_rel, fields=ABILITY_FIELDS)}
        self.assertEqual(abilities["Absorption"], "Поглощение ГХ")
        self.assertEqual(abilities["Anger"], "Гнев")
        stats = {(r["category"], r["english"]): r["russian"] for r in fixture.bare_rows(stats_rel, fields=STATS_FIELDS)}
        self.assertEqual(stats[("Combat", "Strength")], "Сила ГХ")
        self.assertEqual(stats[("Combat", "Crit Chance")], "Шанс крита")
        self.assertEqual(fixture.bare_branches(), ["main"])

    def test_push_clones_missing_data_repo(self):
        fixture = self.fixture
        fixture.set_local_items([item_row("A", "Apple", "Яблоко", "TRANSLATED"), item_row("B", "Banana", "Банан", "APPROVED"), item_row("C", "Cherry")])
        fresh_repo = self.tmp / "fresh" / "SkyTranslate-data"
        gh = fixture.studio(data_repo=fresh_repo, data_remote_url=str(fixture.bare), token="")
        result = gh.push_data()
        self.assertTrue(result["pushed"])
        self.assertTrue((fresh_repo / ".git").exists(), "недостающий data-репозиторий склонирован")
        self.assertEqual(fixture.bare_rows()[0]["ru_name"], "Яблоко")
        self.assertEqual(fixture.bare_ref(), result["commit"])
        self.assertEqual(parse_rows((fixture.data / MISC).read_bytes())[0]["ru_name"], "Яблоко")


# ---------------------------------------------------------------------------
# 3. Pull requests (mock GitHub API + local bare remotes)
# ---------------------------------------------------------------------------


class PullRequestTests(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="st-pr-"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        self.fixture = DataRepoFixture(self.tmp)

    def local_edit(self):
        self.fixture.set_local_items(
            [
                item_row("A", "Apple", "Яблоко", "TRANSLATED"),
                item_row("B", "Banana", "Банан", "APPROVED"),
                item_row("C", "Cherry"),
                item_row("D", "Date", "Финик", "TRANSLATED"),
            ]
        )

    def test_data_pr_creates_branch_and_calls_api_without_touching_main(self):
        fixture = self.fixture
        self.local_edit()
        fixture.remote_commit(
            {
                MISC: csv_bytes(
                    ITEM_FIELDS,
                    [
                        item_row("A", "Apple", "Яблоко ГХ", "APPROVED"),
                        item_row("B", "Banana", "Банан", "APPROVED"),
                        item_row("C", "Cherry", "Вишня", "TRANSLATED"),
                    ],
                )
            }
        )
        mock = MockAPI((201, {"html_url": "https://github.com/test/data/pull/42", "number": 42}))
        gh = fixture.studio(api_func=mock)
        local_before = (fixture.data / MISC).read_bytes()
        main_before = fixture.bare_ref()

        preview = gh.create_pull_request(dry_run=True, branch="studio/20261218-120000")
        self.assertTrue(preview["dry_run"])
        self.assertEqual(preview["kind"], "data_pr")
        self.assertEqual(preview["repo"], "test/data")
        self.assertEqual(preview["base"], "main")
        self.assertEqual(preview["proposed_branch"], "studio/20261218-120000")
        self.assertTrue(preview["needs_merge"])
        self.assertTrue(preview["has_changes"])
        self.assertEqual(mock.calls, [], "dry-run не вызывает GitHub API")
        self.assertEqual(fixture.bare_branches(), ["main"], "dry-run не создаёт ветку")
        self.assertEqual(fixture.bare_ref(), main_before)

        result = gh.create_pull_request(
            branch="studio/20261218-120000",
            title="Мой PR",
            body="Описание PR",
        )
        self.assertTrue(result["created"])
        self.assertEqual(result["pr_url"], "https://github.com/test/data/pull/42")
        self.assertEqual(result["pr_number"], 42)
        self.assertEqual(result["branch"], "studio/20261218-120000")
        self.assertEqual(result["base"], "main")
        self.assertTrue(result["needs_merge"])
        self.assertTrue(result["commit"])
        self.assertEqual(len(mock.calls), 1)
        call = mock.calls[0]
        self.assertEqual(call["method"], "POST")
        self.assertEqual(call["url"], "https://api.github.com/repos/test/data/pulls")
        self.assertEqual(call["token"], "test-token")
        self.assertEqual(call["payload"]["title"], "Мой PR")
        self.assertEqual(call["payload"]["head"], "studio/20261218-120000")
        self.assertEqual(call["payload"]["base"], "main")
        self.assertEqual(call["payload"]["body"], "Описание PR")
        self.assertFalse(call["payload"]["draft"])

        # main не изменён, ветка содержит объединённый результат.
        self.assertEqual(fixture.bare_ref("main"), main_before)
        self.assertIn("studio/20261218-120000", fixture.bare_branches())
        branch_rows = {r["id"]: r for r in fixture.bare_rows(ref="studio/20261218-120000")}
        self.assertEqual([r["id"] for r in fixture.bare_rows(ref="studio/20261218-120000")], ["A", "B", "C", "D"])
        self.assertEqual(branch_rows["A"]["ru_name"], "Яблоко ГХ")
        self.assertEqual(branch_rows["C"]["ru_name"], "Вишня")
        self.assertEqual(branch_rows["D"]["ru_name"], "Финик")
        # Локальные данные и base-снимок не тронуты (PR — не push в main).
        self.assertEqual((fixture.data / MISC).read_bytes(), local_before)
        self.assertFalse((fixture.data / ".studio_sync").exists())
        self.assertFalse((fixture.data / "backups").exists())

    def test_data_pr_default_title_and_body(self):
        fixture = self.fixture
        self.local_edit()
        mock = MockAPI()
        gh = fixture.studio(api_func=mock)
        main_before = fixture.bare_ref()
        result = gh.create_pull_request()
        self.assertTrue(result["created"])
        self.assertEqual(len(mock.calls), 1)
        payload = mock.calls[0]["payload"]
        self.assertEqual(payload["title"], "Studio: обновление базы переводов")
        self.assertTrue(payload["head"].startswith("studio/"))
        self.assertEqual(payload["base"], "main")
        self.assertIn("SkyTranslate Studio", payload["body"])
        self.assertIn("Правила объединения", payload["body"])
        self.assertIn(MISC, payload["body"])
        self.assertEqual(fixture.bare_ref("main"), main_before)

    def test_data_pr_without_changes_creates_nothing(self):
        fixture = self.fixture
        mock = MockAPI()
        gh = fixture.studio(api_func=mock)
        preview = gh.create_pull_request(dry_run=True)
        self.assertFalse(preview["has_changes"])
        result = gh.create_pull_request(branch="studio/nochanges")
        self.assertFalse(result["created"])
        self.assertTrue(result["no_changes"])
        self.assertIsNone(result["pr_url"])
        self.assertEqual(mock.calls, [])
        self.assertEqual(fixture.bare_branches(), ["main"])

    def test_data_pr_api_failure_reports_pushed_branch(self):
        fixture = self.fixture
        self.local_edit()
        mock = MockAPI((422, {"message": "Validation Failed", "errors": [{"message": "A pull request already exists"}]}))
        gh = fixture.studio(api_func=mock)
        main_before = fixture.bare_ref()
        local_before = (fixture.data / MISC).read_bytes()
        with self.assertRaises(ts.GitHubError) as ctx:
            gh.create_pull_request(branch="studio/api-fail")
        self.assertEqual(ctx.exception.code, "api_error")
        self.assertTrue(ctx.exception.details.get("pushed_branch"))
        self.assertEqual(ctx.exception.details.get("branch"), "studio/api-fail")
        self.assertTrue(ctx.exception.details.get("commit"))
        self.assertEqual(len(mock.calls), 1)
        self.assertIn("studio/api-fail", fixture.bare_branches(), "ветка остаётся на GitHub, чтобы PR можно было открыть вручную")
        self.assertEqual(fixture.bare_ref("main"), main_before)
        self.assertEqual((fixture.data / MISC).read_bytes(), local_before)

    def test_data_pr_missing_token_and_invalid_branch(self):
        fixture = self.fixture
        self.local_edit()
        mock = MockAPI()
        gh_no_token = fixture.studio(token="", api_func=mock)
        preview = gh_no_token.create_pull_request(dry_run=True)
        self.assertFalse(preview["token_available"])
        self.assertTrue(preview["token_required"])
        with self.assertRaises(ts.GitHubError) as ctx:
            gh_no_token.create_pull_request(branch="studio/no-token")
        self.assertEqual(ctx.exception.code, "token_missing")
        self.assertEqual(mock.calls, [])
        self.assertEqual(fixture.bare_branches(), ["main"])

        gh = fixture.studio(api_func=mock)
        with self.assertRaises(ts.GitHubError) as ctx2:
            gh.create_pull_request(branch="feature/not-allowed")
        self.assertEqual(ctx2.exception.code, "bad_branch")
        self.assertEqual(mock.calls, [])
        self.assertEqual(fixture.bare_branches(), ["main"])
        self.assertNotIn("feature/not-allowed", fixture.bare_branches())

    def test_data_pr_branch_collision_gets_suffix(self):
        fixture = self.fixture
        self.local_edit()
        # Создаём ветку studio/taken на GitHub от текущего main.
        other = self.tmp / "collision-clone"
        run_git(["clone", "-q", str(fixture.bare), str(other)])
        run_git(["config", "user.email", "c@example.com"], cwd=other)
        run_git(["config", "user.name", "C"], cwd=other)
        run_git(["checkout", "-qb", "studio/taken"], cwd=other)
        (other / "note.txt").write_text("x\n", encoding="utf-8")
        run_git(["add", "-A"], cwd=other)
        run_git(["commit", "-qm", "taken"], cwd=other)
        run_git(["push", "-q", "origin", "studio/taken"], cwd=other)
        mock = MockAPI()
        gh = fixture.studio(api_func=mock)
        result = gh.create_pull_request(branch="studio/taken")
        self.assertTrue(result["created"])
        self.assertNotEqual(result["branch"], "studio/taken")
        self.assertTrue(result["branch"].startswith("studio/taken-"))
        self.assertEqual(mock.calls[0]["payload"]["head"], result["branch"])
        self.assertIn(result["branch"], fixture.bare_branches())


class StudioPrTests(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="st-studio-pr-"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        self.data = DataRepoFixture(self.tmp)
        self.code = CodeRepoFixture(self.tmp)

    def studio_gh(self, **kwargs):
        params = dict(
            category_dir=self.data.cat,
            glossary_path=self.data.glossary,
            data_repo=self.data.repo,
            repo="test/data",
            branch="main",
            token="test-token",
            git_askpass=str(self.tmp / "no-askpass.sh"),
            code_repo_dir=self.code.local,
            code_repo="test/code",
            code_branch="main",
        )
        params.update(kwargs)
        return ts.GitHubSync(**params)

    def test_studio_pr_pushes_only_studio_files(self):
        code = self.code
        code.modify()
        mock = MockAPI((201, {"html_url": "https://github.com/test/code/pull/7", "number": 7}))
        gh = self.studio_gh(api_func=mock)
        code_main_before = code.bare_ref("main")
        data_main_before = self.data.bare_ref("main")
        data_local_before = (self.data.data / MISC).read_bytes()

        preview = gh.create_studio_pr(dry_run=True, branch="studio/20261218-130000")
        self.assertEqual(preview["kind"], "studio_pr")
        self.assertEqual(preview["repo"], "test/code")
        self.assertEqual(preview["base"], "main")
        self.assertEqual(preview["proposed_branch"], "studio/20261218-130000")
        self.assertTrue(preview["has_changes"])
        self.assertEqual(
            preview["changed_files"],
            ["tools/translate_studio.py", "tools/translate_studio.html", "tools/test_translate_studio_git.py"],
        )
        self.assertNotIn("README.md", preview["changed_files"], "посторонние локальные правки не попадают в PR студии")
        self.assertTrue(preview["token_required"])
        self.assertTrue(preview["token_available"])
        self.assertEqual(mock.calls, [])
        self.assertEqual(code.bare_branches(), ["main"])

        result = gh.create_studio_pr(branch="studio/20261218-130000", title="Studio: кнопки GitHub")
        self.assertTrue(result["created"])
        self.assertEqual(result["pr_url"], "https://github.com/test/code/pull/7")
        self.assertEqual(result["pr_number"], 7)
        self.assertEqual(result["branch"], "studio/20261218-130000")
        self.assertEqual(result["repo"], "test/code")
        self.assertEqual(len(mock.calls), 1)
        call = mock.calls[0]
        self.assertEqual(call["url"], "https://api.github.com/repos/test/code/pulls")
        self.assertEqual(call["payload"]["title"], "Studio: кнопки GitHub")
        self.assertEqual(call["payload"]["head"], "studio/20261218-130000")
        self.assertEqual(call["payload"]["base"], "main")
        self.assertIn("tools/translate_studio.py", call["payload"]["body"])

        # main кода не изменён; ветка содержит обновлённую студию и тесты, publish_data.py сохранён.
        self.assertEqual(code.bare_ref("main"), code_main_before)
        self.assertIn("studio/20261218-130000", code.bare_branches())
        self.assertEqual(code.bare_show("studio/20261218-130000", "tools/translate_studio.py"), "# new studio py with GitHub sync\n")
        self.assertEqual(code.bare_show("studio/20261218-130000", "tools/translate_studio.html"), "<!-- new studio html with buttons -->\n")
        self.assertEqual(code.bare_show("studio/20261218-130000", "tools/test_translate_studio_git.py"), "# new tests\n")
        self.assertEqual(code.bare_show("studio/20261218-130000", "tools/publish_data.py"), "# publish data stays\n")
        self.assertEqual(code.bare_show("studio/20261218-130000", "README.md"), "# SkyTranslate\n", "локальный README не входит в PR")
        # Данные не затронуты.
        self.assertEqual(self.data.bare_ref("main"), data_main_before)
        self.assertEqual((self.data.data / MISC).read_bytes(), data_local_before)
        self.assertFalse((self.data.data / ".studio_sync").exists())

    def test_studio_pr_no_changes(self):
        mock = MockAPI()
        gh = self.studio_gh(api_func=mock)
        preview = gh.create_studio_pr(dry_run=True)
        self.assertFalse(preview["has_changes"])
        self.assertEqual(preview["changed_files"], [])
        result = gh.create_studio_pr(branch="studio/unchanged")
        self.assertFalse(result["created"])
        self.assertTrue(result["no_changes"])
        self.assertEqual(mock.calls, [])
        self.assertEqual(self.code.bare_branches(), ["main"])

    def test_studio_pr_missing_token_and_api_failure(self):
        code = self.code
        code.modify()
        mock = MockAPI()
        gh_no_token = self.studio_gh(token="", api_func=mock)
        with self.assertRaises(ts.GitHubError) as ctx:
            gh_no_token.create_studio_pr(branch="studio/no-token")
        self.assertEqual(ctx.exception.code, "token_missing")
        self.assertEqual(mock.calls, [])
        self.assertEqual(code.bare_branches(), ["main"])

        failing = MockAPI((403, {"message": "Resource not accessible by integration"}))
        gh = self.studio_gh(api_func=failing)
        with self.assertRaises(ts.GitHubError) as ctx2:
            gh.create_studio_pr(branch="studio/api-fail")
        self.assertEqual(ctx2.exception.code, "api_error")
        self.assertTrue(ctx2.exception.details.get("pushed_branch"))
        self.assertEqual(len(failing.calls), 1)
        self.assertIn("studio/api-fail", code.bare_branches())
        self.assertIn("studio/api-fail", ctx2.exception.details.get("branch", ""))
        self.assertEqual(code.bare_ref("main"), git_text(["--git-dir", str(code.bare), "rev-parse", "main"]))


# ---------------------------------------------------------------------------
# 4. HTTP endpoints
# ---------------------------------------------------------------------------


class HttpHarness:
    def __init__(self, fixture: DataRepoFixture, github: ts.GitHubSync):
        self.fixture = fixture
        self.github = github
        self._missing = object()
        self._saved = {}
        self.server = None
        self.thread = None

    def start(self):
        for name in ("store", "token", "github", "log_message"):
            self._saved[name] = getattr(ts.StudioHandler, name, self._missing)
        ts.StudioHandler.store = ts.StudioStore(self.fixture.cat, self.fixture.glossary)
        ts.StudioHandler.token = STUDIO_TOKEN
        ts.StudioHandler.github = self.github
        ts.StudioHandler.log_message = lambda self, fmt, *args: None
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), ts.StudioHandler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base = f"http://127.0.0.1:{self.server.server_address[1]}"
        return self

    def stop(self):
        if self.server is not None:
            self.server.shutdown()
            self.server.server_close()
            self.server = None
        if self.thread is not None:
            self.thread.join(timeout=5)
            self.thread = None
        for name, value in self._saved.items():
            if value is self._missing:
                try:
                    delattr(ts.StudioHandler, name)
                except AttributeError:
                    pass
            else:
                setattr(ts.StudioHandler, name, value)

    def request(self, method, path, body=None, token=STUDIO_TOKEN):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        req = urllib.request.Request(self.base + path, data=data, method=method)
        if body is not None:
            req.add_header("Content-Type", "application/json")
        if token is not None:
            req.add_header("X-Studio-Token", token)
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                raw = resp.read()
                content_type = resp.headers.get("Content-Type", "")
                return resp.status, (json.loads(raw) if "json" in content_type else raw.decode("utf-8", "replace"))
        except urllib.error.HTTPError as exc:
            try:
                raw = exc.read()
            finally:
                exc.close()
            try:
                return exc.code, json.loads(raw)
            except Exception:
                return exc.code, raw.decode("utf-8", "replace")


class HttpEndpointTests(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="st-http-"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        self.fixture = DataRepoFixture(self.tmp)
        self.mock = MockAPI()
        self.github = self.fixture.studio(api_func=self.mock)
        self.harness = HttpHarness(self.fixture, self.github)
        self.addCleanup(self.harness.stop)
        self.harness.start()

    def test_html_bootstrap_and_csrf(self):
        status, page = self.harness.request("GET", "/", token=None)
        self.assertEqual(status, 200)
        self.assertIn("SkyTranslate Studio", page)
        self.assertIn("Запушить на GitHub", page)
        self.assertIn("Пул-реквест", page)
        self.assertIn("githubPushBtn", page)
        self.assertIn("githubPrBtn", page)
        self.assertIn(STUDIO_TOKEN, page)
        self.assertNotIn("__STUDIO_TOKEN__", page)

        status, boot = self.harness.request("GET", "/api/bootstrap", token=None)
        self.assertEqual(status, 200)
        self.assertEqual([i["id"] for i in boot["items"]], ["A", "B", "C"])
        self.assertTrue(all("uid" in item for item in boot["items"]))
        self.assertEqual(len(boot["abilities"]), 2)

        # CSRF: POST без/с неверным X-Studio-Token -> 403, ничего не меняется.
        status, body = self.harness.request("POST", "/api/push-github", {"dry_run": True}, token=None)
        self.assertEqual(status, 403)
        self.assertFalse(body["ok"])
        status, body = self.harness.request("POST", "/api/push-github", {"dry_run": True}, token="wrong")
        self.assertEqual(status, 403)
        self.assertEqual(self.fixture.bare_branches(), ["main"])
        self.assertEqual(self.fixture.bare_rows()[0]["ru_name"], "")

    def test_http_push_preview_execute_and_reload(self):
        fixture = self.fixture
        fixture.remote_commit(
            {
                MISC: csv_bytes(
                    ITEM_FIELDS,
                    [
                        item_row("A", "Apple"),
                        item_row("B", "Banana", "Банан", "APPROVED"),
                        item_row("C", "Cherry", "Вишня", "TRANSLATED"),
                    ],
                )
            }
        )
        # Сохраняем локальную правку через существующий /api/save.
        status, saved = self.harness.request(
            "POST",
            "/api/save",
            {
                "updates": [
                    {
                        "kind": "item",
                        "file": "misc.csv",
                        "row_idx": 0,
                        "id": "A",
                        "fields": {"ru_name": "Яблоко", "name_status": "TRANSLATED"},
                    }
                ]
            },
        )
        self.assertEqual(status, 200)
        self.assertTrue(saved["ok"])
        self.assertEqual(saved["changed_cells"], 2)

        head_before = fixture.bare_ref()
        status, preview = self.harness.request("POST", "/api/push-github", {"dry_run": True})
        self.assertEqual(status, 200)
        self.assertTrue(preview["dry_run"])
        self.assertTrue(preview["needs_merge"])
        self.assertTrue(preview["has_changes"])
        self.assertEqual(preview["files_to_push"], [MISC])
        self.assertTrue(preview["merge_warning"])
        self.assertEqual(fixture.bare_ref(), head_before, "dry-run не пушит")
        self.assertEqual(fixture.bare_rows()[2]["ru_name"], "Вишня")

        status, result = self.harness.request("POST", "/api/push-github", {"dry_run": False, "confirmed": True})
        self.assertEqual(status, 200)
        self.assertTrue(result["pushed"])
        self.assertTrue(result["needs_merge"])
        self.assertTrue(result["commit"])
        self.assertTrue(result["commit_url"].startswith("https://github.com/test/data/commit/"))
        self.assertIsNotNone(result["backup_dir"])
        rows = {r["id"]: r for r in fixture.bare_rows()}
        self.assertEqual(rows["A"]["ru_name"], "Яблоко")
        self.assertEqual(rows["A"]["name_status"], "TRANSLATED")
        self.assertEqual(rows["C"]["ru_name"], "Вишня")
        self.assertEqual(rows["B"]["ru_name"], "Банан")

        # Store перечитан после push: bootstrap показывает объединённые значения.
        status, boot = self.harness.request("GET", "/api/bootstrap")
        self.assertEqual(status, 200)
        items = {i["id"]: i for i in boot["items"]}
        self.assertEqual(items["A"]["ru_name"], "Яблоко")
        self.assertEqual(items["C"]["ru_name"], "Вишня")

    def test_http_pull_request_preview_and_create(self):
        fixture = self.fixture
        # Локальная правка + предпросмотр PR (mock API, ветка не создаётся).
        status, saved = self.harness.request(
            "POST",
            "/api/save",
            {
                "updates": [
                    {
                        "kind": "item",
                        "file": "misc.csv",
                        "row_idx": 0,
                        "id": "A",
                        "fields": {"ru_name": "Яблоко", "name_status": "TRANSLATED"},
                    }
                ]
            },
        )
        self.assertEqual(status, 200)
        main_before = fixture.bare_ref()
        status, preview = self.harness.request("POST", "/api/pull-request", {"dry_run": True})
        self.assertEqual(status, 200)
        self.assertTrue(preview["dry_run"])
        self.assertEqual(preview["kind"], "data_pr")
        self.assertTrue(preview["has_changes"])
        self.assertTrue(preview["proposed_branch"].startswith("studio/"))
        self.assertEqual(self.mock.calls, [])
        self.assertEqual(fixture.bare_branches(), ["main"])

        status, result = self.harness.request(
            "POST",
            "/api/pull-request",
            {"dry_run": False, "confirmed": True, "branch": preview["proposed_branch"], "title": "HTTP PR"},
        )
        self.assertEqual(status, 200)
        self.assertTrue(result["created"])
        self.assertEqual(result["pr_url"], "https://github.com/test/data/pull/42")
        self.assertEqual(len(self.mock.calls), 1)
        self.assertEqual(self.mock.calls[0]["payload"]["head"], preview["proposed_branch"])
        self.assertEqual(self.mock.calls[0]["payload"]["title"], "HTTP PR")
        self.assertEqual(fixture.bare_ref("main"), main_before)
        self.assertIn(preview["proposed_branch"], fixture.bare_branches())

    def test_http_errors_are_json(self):
        status, body = self.harness.request("POST", "/api/pull-request", {"dry_run": False})
        # Нет локальных изменений: API не вызывается, created=False.
        self.assertEqual(status, 200)
        self.assertFalse(body["created"])
        self.assertTrue(body.get("no_changes"))

        # Без GitHub-интеграции endpoint отвечает 503, а не падает.
        old = ts.StudioHandler.github
        ts.StudioHandler.github = None
        try:
            status, body = self.harness.request("POST", "/api/push-github", {"dry_run": True})
            self.assertEqual(status, 503)
            self.assertEqual(body["code"], "not_configured")
        finally:
            ts.StudioHandler.github = old


# ---------------------------------------------------------------------------
# 5. CLI smoke test: real Studio process with temp data, no browser
# ---------------------------------------------------------------------------


class CliSmokeTests(unittest.TestCase):
    def test_studio_starts_with_temp_data_and_answers_bootstrap(self):
        tmp = Path(tempfile.mkdtemp(prefix="st-cli-"))
        self.addCleanup(shutil.rmtree, tmp, ignore_errors=True)
        fixture = DataRepoFixture(tmp)
        env = os.environ.copy()
        env["GITHUB_TOKEN"] = ""
        env["GH_TOKEN"] = ""
        (tmp / "home").mkdir(parents=True, exist_ok=True)
        env["HOME"] = str(tmp / "home")  # изолируем от реального ~/.config/skytranslate/github_token
        cmd = [
            sys.executable,
            "-u",
            str(HERE / "translate_studio.py"),
            "--no-browser",
            "--port",
            "0",
            "--dir",
            str(fixture.cat),
            "--glossary",
            str(fixture.glossary),
            "--data-repo",
            str(fixture.repo),
            "--repo",
            "test/data",
            "--branch",
            "main",
            "--token-file",
            str(tmp / "no-token-file"),
            "--code-repo-dir",
            str(tmp),
        ]
        proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env, cwd=str(tmp))
        self.addCleanup(self._terminate, proc)
        lines = []
        url = None
        q: "queue.Queue[str]" = queue.Queue()

        def reader():
            assert proc.stdout is not None
            for line in proc.stdout:
                q.put(line)
            q.put("")

        thread = threading.Thread(target=reader, daemon=True)
        thread.start()
        deadline = time.time() + 15
        while time.time() < deadline:
            try:
                line = q.get(timeout=0.5)
            except queue.Empty:
                if proc.poll() is not None:
                    break
                continue
            if line == "":
                break
            lines.append(line)
            if line.startswith("SkyTranslate Studio: http://"):
                url = line.split("SkyTranslate Studio:", 1)[1].strip()
            elif line.startswith("Ctrl+C to stop."):
                break
        output = "".join(lines)
        self.assertIsNotNone(url, f"Studio не напечатал URL. Вывод:\n{output}\nstderr:\n{proc.stderr.read() if proc.stderr else ''}")
        self.assertIn("GitHub: test/data@main", output)
        self.assertIn("токен: не найден", output)
        status, boot = None, None
        for _ in range(20):
            try:
                with urllib.request.urlopen(url.rstrip("/") + "/api/bootstrap", timeout=3) as resp:
                    status = resp.status
                    boot = json.loads(resp.read().decode("utf-8"))
                    break
            except Exception:
                time.sleep(0.2)
        self.assertEqual(status, 200)
        self.assertIsNotNone(boot)
        self.assertEqual([item["id"] for item in boot["items"]], ["A", "B", "C"])
        self.assertIn("misc.csv", [file["file"] for file in boot["files"]])
        proc.terminate()
        try:
            proc.wait(timeout=8)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=5)

    @staticmethod
    def _terminate(proc):
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=5)
        if proc.stdout is not None:
            try:
                proc.stdout.close()
            except Exception:
                pass


if __name__ == "__main__":
    unittest.main(verbosity=2)
