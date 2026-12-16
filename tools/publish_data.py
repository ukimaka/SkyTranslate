#!/usr/bin/env python3
"""
Публикация базы SkyTranslate:
  source CSV (data/items_by_category + glossary_draft.csv)
    -> SkyTranslate-data (git commit/push)
    -> manifest.json + ZIP + SHA-256
    -> GitHub Release data-<version> с ассетами.

Запуск (из репозитория кода):
  python3 tools/publish_data.py                 # sync + commit + push + release
  python3 tools/publish_data.py --no-push       # только собрать локально
  python3 tools/publish_data.py --no-release    # push без GitHub Release
  python3 tools/publish_data.py --version 2026121606

Токен: ~/.config/skytranslate/github_token или GITHUB_TOKEN.
Нужны права Contents: Read and write для ukimaka/SkyTranslate-data.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path
from urllib import request, error

HERE = Path(__file__).resolve().parent
CODE_REPO = HERE.parent
DEFAULT_SOURCE = CODE_REPO.parent / "SkyTranslate" / "data"
DEFAULT_DATA_REPO = CODE_REPO.parent / "SkyTranslate-data"
DEFAULT_DIST = CODE_REPO / "dist" / "data"
DEFAULT_REPO = "ukimaka/SkyTranslate-data"


def sha256_file(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def utc_now() -> str:
    return dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def read_token(args) -> str:
    if args.token_file:
        p = Path(args.token_file)
        if p.is_file() and p.read_text(encoding="utf-8").strip():
            return p.read_text(encoding="utf-8").strip()
    env = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if env and env.strip():
        return env.strip()
    p = Path.home() / ".config" / "skytranslate" / "github_token"
    if p.is_file() and p.read_text(encoding="utf-8").strip():
        return p.read_text(encoding="utf-8").strip()
    return ""


def askpass_env() -> dict:
    env = os.environ.copy()
    env["GIT_ASKPASS"] = str(Path.home() / ".config" / "skytranslate" / "git-askpass.sh")
    env["GIT_TERMINAL_PROMPT"] = "0"
    return env


def run(cmd, cwd=None, check=True, env=None):
    print("+", " ".join(str(c) for c in cmd))
    r = subprocess.run(cmd, cwd=cwd, env=env, text=True, capture_output=True)
    if r.stdout.strip():
        print(r.stdout.strip())
    if r.stderr.strip():
        print(r.stderr.strip(), file=sys.stderr)
    if check and r.returncode != 0:
        raise SystemExit(f"команда не выполнена (код {r.returncode}): {' '.join(str(c) for c in cmd)}")
    return r


def api(method: str, url: str, token: str, data: bytes | None = None, content_type: str = "application/json"):
    req = request.Request(url, data=data, method=method)
    req.add_header("Authorization", f"Bearer {token}")
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("User-Agent", "SkyTranslate-publisher/1.0")
    if data is not None:
        req.add_header("Content-Type", content_type)
    try:
        with request.urlopen(req, timeout=90) as resp:
            body = resp.read()
            return resp.status, (json.loads(body.decode("utf-8")) if body else None)
    except error.HTTPError as e:
        body = e.read().decode("utf-8", "replace")
        try:
            parsed = json.loads(body)
        except Exception:
            parsed = {"message": body}
        return e.code, parsed


def sync_source(source: Path, data_repo: Path, license_file: Path) -> None:
    items_src = source / "items_by_category"
    if not items_src.is_dir():
        raise SystemExit(f"Нет каталога с CSV: {items_src}")
    items_dst = data_repo / "items_by_category"
    items_dst.mkdir(parents=True, exist_ok=True)
    src_names = sorted(p.name for p in items_src.glob("*.csv"))
    for name in src_names:
        shutil.copy2(items_src / name, items_dst / name)
    # Убираем устаревшие CSV из data-репо (только CSV в items_by_category).
    for old in items_dst.glob("*.csv"):
        if old.name not in src_names:
            old.unlink()
    gloss = source / "glossary_draft.csv"
    if gloss.is_file():
        shutil.copy2(gloss, data_repo / "glossary_draft.csv")
    if not (data_repo / "LICENSE").exists() and license_file.is_file():
        shutil.copy2(license_file, data_repo / "LICENSE")
    if not (data_repo / "README.md").exists():
        (data_repo / "README.md").write_text("# SkyTranslate-data\n\nБаза переводов и data-релизы для SkyTranslate.\n", encoding="utf-8")


def make_index(data_repo: Path) -> list[str]:
    files = sorted(f"items_by_category/{p.name}" for p in (data_repo / "items_by_category").glob("*.csv"))
    if (data_repo / "glossary_draft.csv").is_file():
        files.append("glossary_draft.csv")
    if (data_repo / "glossary.csv").is_file():
        files.append("glossary.csv")
    (data_repo / "index.txt").write_text("\n".join(files) + "\n", encoding="utf-8")
    return files


def choose_version(data_repo: Path, explicit: str | None) -> str:
    old = 0
    mf = data_repo / "manifest.json"
    if mf.is_file():
        try:
            old = int(str(json.loads(mf.read_text(encoding="utf-8")).get("data_version", 0)).replace(".", ""))
        except Exception:
            old = 0
    if explicit:
        v = int("".join(ch for ch in explicit if ch.isdigit()) or "0")
        if v <= 0:
            raise SystemExit("--version должен содержать цифры")
        return str(v)
    stamp = int(dt.datetime.now(dt.timezone.utc).strftime("%Y%m%d%H"))
    return str(max(old + 1, stamp))


def build_manifest(data_repo: Path, version: str, files: list[str]) -> dict:
    file_hashes = {}
    for rel in files + ["index.txt"]:
        p = data_repo / rel
        if p.is_file():
            file_hashes[rel] = sha256_file(p)
    return {
        "format_version": 1,
        "data_version": int(version),
        "generated_at": utc_now(),
        "license": "MIT",
        "note": "Canonical SkyTranslate base. English keys/lore derived from NEU-REPO (MIT).",
        "files": file_hashes,
    }


def make_zip(data_repo: Path, base_manifest: dict, out_zip: Path, version: str) -> None:
    out_zip.parent.mkdir(parents=True, exist_ok=True)
    tmp = out_zip.with_suffix(".zip.tmp")
    with zipfile.ZipFile(tmp, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for p in sorted((data_repo / "items_by_category").glob("*.csv")):
            z.write(p, f"items_by_category/{p.name}")
        for name in ("glossary_draft.csv", "glossary.csv", "index.txt"):
            p = data_repo / name
            if p.is_file():
                z.write(p, name)
        z.writestr("manifest.json", json.dumps(base_manifest, ensure_ascii=False, indent=2) + "\n")
    tmp.replace(out_zip)


def sync_snapshot(data_repo: Path) -> None:
    """Положить каноническую базу в репозиторий кода (data_snapshot) для воспроизводимой сборки jar."""
    dst = CODE_REPO / "data_snapshot"
    dst.mkdir(parents=True, exist_ok=True)
    items_dst = dst / "items_by_category"
    items_dst.mkdir(parents=True, exist_ok=True)
    src_names = sorted(p.name for p in (data_repo / "items_by_category").glob("*.csv"))
    for name in src_names:
        shutil.copy2(data_repo / "items_by_category" / name, items_dst / name)
    for old in items_dst.glob("*.csv"):
        if old.name not in src_names:
            old.unlink()
    for name in ("glossary_draft.csv", "glossary.csv", "index.txt", "manifest.json"):
        if (data_repo / name).is_file():
            shutil.copy2(data_repo / name, dst / name)
    print(f"Снапшот базы обновлён: {dst}")


def git_sync(data_repo: Path, version: str, push: bool) -> bool:
    env = askpass_env()
    if not (data_repo / ".git").exists():
        run(["git", "init", "--object-format=sha256", "-b", "main"], cwd=data_repo, env=env)
        run(["git", "remote", "add", "origin", DEFAULT_REPO_URL], cwd=data_repo, env=env)
    run(["git", "add", "-A"], cwd=data_repo, env=env)
    st = run(["git", "status", "--porcelain"], cwd=data_repo, env=env, check=False)
    if st.stdout.strip():
        run(["git", "-c", "user.name=ukimaka", "-c", "user.email=ukimaka@users.noreply.github.com", "commit", "-m", f"Update base to {version}"], cwd=data_repo, env=env)
    else:
        print("В data-репо нет изменений для коммита.")
    if push:
        run(["git", "push", "origin", "main"], cwd=data_repo, env=env)
        run(["git", "tag", "-f", f"data-{version}"], cwd=data_repo, env=env)
        run(["git", "push", "-f", "origin", f"data-{version}"], cwd=data_repo, env=env)
    return bool(st.stdout.strip())


DEFAULT_REPO_URL = "https://github.com/ukimaka/SkyTranslate-data.git"


def release(repo: str, token: str, version: str, dist: Path, zip_name: str, manifest_path: Path, files_count: int) -> None:
    tag = f"data-{version}"
    status, rel = api("GET", f"https://api.github.com/repos/{repo}/releases/tags/{tag}", token)
    if status == 404:
        body = {
            "tag_name": tag,
            "target_commitish": "main",
            "name": f"База SkyTranslate {version}",
            "body": f"База переводов SkyTranslate, версия {version}.\n\n- CSV: {files_count} файлов\n- Формат: 1\n- SHA-256 ZIP: `{sha256_file(dist / zip_name)}`\n\nМод скачивает этот релиз автоматически (при запуске и раз в 24 часа); пересборка jar не требуется.",
            "draft": False,
            "prerelease": False,
        }
        status, rel = api("POST", f"https://api.github.com/repos/{repo}/releases", token, json.dumps(body).encode("utf-8"))
    if status not in (200, 201) or not rel:
        raise RuntimeError(f"GitHub release: HTTP {status}: {rel}")
    release_id = rel["id"]
    for asset_path, name, ctype in [(dist / zip_name, zip_name, "application/zip"), (manifest_path, "manifest.json", "application/json")]:
        data = asset_path.read_bytes()
        # Удалить существующий ассет с тем же именем при повторной публикации
        status, assets = api("GET", f"https://api.github.com/repos/{repo}/releases/{release_id}/assets?per_page=100", token)
        if status == 200 and isinstance(assets, list):
            for a in assets:
                if a.get("name") == name:
                    api("DELETE", f"https://api.github.com/repos/{repo}/releases/assets/{a['id']}", token)
        upload_url = f"https://uploads.github.com/repos/{repo}/releases/{release_id}/assets?name={name}"
        req = request.Request(upload_url, data=data, method="POST")
        req.add_header("Authorization", f"Bearer {token}")
        req.add_header("Accept", "application/vnd.github+json")
        req.add_header("Content-Type", ctype)
        req.add_header("User-Agent", "SkyTranslate-publisher/1.0")
        try:
            with request.urlopen(req, timeout=180) as resp:
                print(f"Загружен ассет {name}: HTTP {resp.status}")
        except error.HTTPError as e:
            raise RuntimeError(f"Загрузка {name}: HTTP {e.code}: {e.read().decode('utf-8', 'replace')[:300]}")
    print(f"Релиз: https://github.com/{repo}/releases/tag/{tag}")


def main() -> int:
    ap = argparse.ArgumentParser(description="Сборка и публикация базы SkyTranslate")
    ap.add_argument("--source", type=Path, default=DEFAULT_SOURCE)
    ap.add_argument("--data-repo", type=Path, default=DEFAULT_DATA_REPO)
    ap.add_argument("--dist", type=Path, default=DEFAULT_DIST)
    ap.add_argument("--repo", default=DEFAULT_REPO)
    ap.add_argument("--version")
    ap.add_argument("--no-push", action="store_true", help="не пушить и не создавать релиз")
    ap.add_argument("--no-release", action="store_true", help="запушить, но не создавать GitHub Release")
    ap.add_argument("--token-file")
    args = ap.parse_args()

    source = args.source.resolve()
    data_repo = args.data_repo.resolve()
    dist = args.dist.resolve()
    data_repo.mkdir(parents=True, exist_ok=True)
    dist.mkdir(parents=True, exist_ok=True)

    print(f"Источник: {source}")
    print(f"Data-репо: {data_repo}")
    sync_source(source, data_repo, CODE_REPO / "LICENSE")
    files = make_index(data_repo)
    version = choose_version(data_repo, args.version)
    base_manifest = build_manifest(data_repo, version, files)
    (data_repo / "manifest.json").write_text(json.dumps(base_manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    zip_name = f"skytranslate-data-{version}.zip"
    out_zip = dist / zip_name
    make_zip(data_repo, base_manifest, out_zip, version)
    zip_sha = sha256_file(out_zip)
    rel_manifest = dict(base_manifest)
    rel_manifest["asset"] = zip_name
    rel_manifest["sha256"] = zip_sha
    rel_manifest["zip_size"] = out_zip.stat().st_size
    manifest_path = dist / "manifest.json"
    manifest_path.write_text(json.dumps(rel_manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (dist / "SHA256SUMS").write_text(f"{zip_sha}  {zip_name}\n{sha256_file(manifest_path)}  manifest.json\n", encoding="utf-8")
    print(f"data_version={version}, CSV={len(files)}, ZIP={out_zip} ({out_zip.stat().st_size} байт), sha256={zip_sha}")
    sync_snapshot(data_repo)

    push = not args.no_push
    if push:
        token = read_token(args)
        if not token:
            print("Токен GitHub не найден: ~/.config/skytranslate/github_token или GITHUB_TOKEN. Сборка осталась локальной.", file=sys.stderr)
            return 2
        git_sync(data_repo, version, push=True)
        if not args.no_release:
            try:
                release(args.repo, token, version, dist, zip_name, manifest_path, len(files))
            except Exception as e:
                print(f"Релиз не создан: {e}", file=sys.stderr)
                print("Если это 403/404 — токену нужны права Contents: Read and write (и доступ к репозиторию).", file=sys.stderr)
                return 3
    else:
        git_sync(data_repo, version, push=False)
        print("--no-push: локальная сборка готова.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
