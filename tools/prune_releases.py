#!/usr/bin/env python3
"""
Очистка GitHub Releases и тегов: оставить только актуальный релиз.

  python3 tools/prune_releases.py --keep-code v0.1.0-alpha.7 --keep-data data-2026121603 [--apply]

Без --apply только показывает, что будет удалено. Токен берётся из ~/.config/skytranslate/github_token
или GITHUB_TOKEN; права Contents: Read and write для обоих репозиториев.
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from urllib import request, error

HOME = Path.home()
CODE_DEFAULT = "ukimaka/SkyTranslate"
DATA_DEFAULT = "ukimaka/SkyTranslate-data"


def token() -> str:
    p = HOME / ".config" / "skytranslate" / "github_token"
    if p.is_file() and p.read_text(encoding="utf-8").strip():
        return p.read_text(encoding="utf-8").strip()
    import os
    return os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or ""


def api(method: str, url: str, tok: str, data=None):
    req = request.Request(url, data=data, method=method)
    req.add_header("Authorization", f"Bearer {tok}")
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("User-Agent", "SkyTranslate-prune/1.0")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with request.urlopen(req, timeout=60) as r:
            body = r.read()
            return r.status, (json.loads(body.decode("utf-8")) if body else None)
    except error.HTTPError as e:
        body = e.read().decode("utf-8", "replace")[:300]
        return e.code, {"message": body}


def list_all(url: str, tok: str):
    out, page = [], 1
    while True:
        sep = "&" if "?" in url else "?"
        status, data = api("GET", f"{url}{sep}per_page=100&page={page}", tok)
        if status != 200 or not isinstance(data, list):
            raise SystemExit(f"GET {url}: HTTP {status}: {data}")
        out.extend(data)
        if len(data) < 100:
            return out
        page += 1


def prune(repo: str, keep: str, tok: str, apply: bool) -> None:
    print(f"=== {repo}: оставляем релиз/тег {keep} ===")
    releases = list_all(f"https://api.github.com/repos/{repo}/releases", tok)
    keep_tag = keep
    for rel in releases:
        tag = rel.get("tag_name", "")
        if tag == keep_tag or rel.get("name", "").endswith(keep):
            print(f"  оставить релиз: {tag} ({rel.get('name')})")
            continue
        print(f"  удалить релиз: {tag} (id={rel['id']}, assets={len(rel.get('assets', []))})")
        if apply:
            st, data = api("DELETE", f"https://api.github.com/repos/{repo}/releases/{rel['id']}", tok)
            if st not in (204, 200):
                print(f"    ОШИБКА: HTTP {st}: {data}")
    refs = list_all(f"https://api.github.com/repos/{repo}/git/matching-refs/tags/", tok)
    for ref in refs:
        tag = ref.get("ref", "").removeprefix("refs/tags/")
        if tag == keep_tag:
            print(f"  оставить тег: {tag}")
            continue
        print(f"  удалить тег: {tag}")
        if apply:
            st, data = api("DELETE", f"https://api.github.com/repos/{repo}/git/refs/tags/{tag}", tok)
            if st not in (204, 200, 422):
                print(f"    ОШИБКА: HTTP {st}: {data}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--keep-code", default="")
    ap.add_argument("--keep-data", default="")
    ap.add_argument("--apply", action="store_true")
    ap.add_argument("--code-repo", default=CODE_DEFAULT)
    ap.add_argument("--data-repo", default=DATA_DEFAULT)
    a = ap.parse_args()
    tok = token()
    if not tok:
        raise SystemExit("Нет GitHub-токена")
    if not a.keep_code and not a.keep_data:
        raise SystemExit("Укажи --keep-code и/или --keep-data")
    if a.keep_code:
        prune(a.code_repo, a.keep_code, tok, a.apply)
    if a.keep_data:
        prune(a.data_repo, a.keep_data, tok, a.apply)
    print("Готово." if a.apply else "Это предпросмотр. Для удаления добавь --apply.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
