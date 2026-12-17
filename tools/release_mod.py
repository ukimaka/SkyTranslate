#!/usr/bin/env python3
"""
Сборка и публикация релиза SkyTranslate.

  python3 tools/release_mod.py --prepare-only     # собрать артефакты локально, без сети/тока
  python3 tools/release_mod.py                    # data-релиз + push кода + тег + GitHub Release

Что делает в режиме публикации:
  1. ./gradlew build
  2. tools/publish_data.py --version <data_version>  (data-репозиторий, тег data-<v>, Release с ZIP/manifest)
  3. git add/commit/push кода, тег v<mod_version>, push тега
  4. GitHub Release v<mod_version> в ukimaka/SkyTranslate с jar + data ZIP + manifest

Токен: ~/.config/skytranslate/github_token (или GITHUB_TOKEN). Нужны права Contents: Read and write
для обоих репозиториев ukimaka/SkyTranslate и ukimaka/SkyTranslate-data.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path
from urllib import request, error

HERE = Path(__file__).resolve().parent
CODE_REPO = HERE.parent
DEFAULT_DATA_REPO = CODE_REPO.parent / "SkyTranslate-data"
DEFAULT_DIST = CODE_REPO / "dist" / "release"
DATA_DIST = CODE_REPO / "dist" / "data"


def sha256_file(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def read_token() -> str:
    for k in ("GITHUB_TOKEN", "GH_TOKEN"):
        v = os.environ.get(k)
        if v and v.strip():
            return v.strip()
    p = Path.home() / ".config" / "skytranslate" / "github_token"
    if p.is_file() and p.read_text(encoding="utf-8").strip():
        return p.read_text(encoding="utf-8").strip()
    return ""


def read_prop(name: str, default: str = "") -> str:
    p = CODE_REPO / "gradle.properties"
    if p.is_file():
        for line in p.read_text(encoding="utf-8").splitlines():
            if line.strip().startswith(name + "="):
                return line.split("=", 1)[1].strip()
    return default


def run(cmd, cwd=None, env=None, check=True):
    print("+", " ".join(str(c) for c in cmd))
    r = subprocess.run(cmd, cwd=cwd, env=env, text=True, capture_output=True)
    if r.stdout.strip():
        print(r.stdout.strip())
    if r.stderr.strip():
        print(r.stderr.strip(), file=sys.stderr)
    if check and r.returncode != 0:
        raise SystemExit(f"команда не выполнена (код {r.returncode}): {' '.join(str(c) for c in cmd)}")
    return r


def askpass_env() -> dict:
    env = os.environ.copy()
    env["GIT_ASKPASS"] = str(Path.home() / ".config" / "skytranslate" / "git-askpass.sh")
    env["GIT_TERMINAL_PROMPT"] = "0"
    return env


def api(method: str, url: str, token: str, data: bytes | None = None, content_type: str = "application/json"):
    req = request.Request(url, data=data, method=method)
    req.add_header("Authorization", f"Bearer {token}")
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("User-Agent", "SkyTranslate-release/1.0")
    if data is not None:
        req.add_header("Content-Type", content_type)
    try:
        with request.urlopen(req, timeout=120) as resp:
            body = resp.read()
            return resp.status, (json.loads(body.decode("utf-8")) if body else None)
    except error.HTTPError as e:
        body = e.read().decode("utf-8", "replace")
        try:
            parsed = json.loads(body)
        except Exception:
            parsed = {"message": body}
        return e.code, parsed


def prepare(mod_version: str, data_version: str, skip_build: bool) -> dict:
    if not skip_build:
        run(["./gradlew", "build", "--console=plain"], cwd=CODE_REPO)
    jar = CODE_REPO / "build" / "libs" / f"skytranslate-{mod_version}.jar"
    if not jar.is_file():
        raise SystemExit(f"Нет jar: {jar} — сборка не удалась?")
    dm_path = DATA_DIST / "manifest.json"
    if not dm_path.is_file():
        raise SystemExit(f"Нет data-манифеста: {dm_path} — сначала python3 tools/publish_data.py --no-push --version {data_version}")
    dm = json.loads(dm_path.read_text(encoding="utf-8"))
    if str(dm.get("data_version")) != str(data_version):
        raise SystemExit(f"dist/data/manifest.json имеет data_version={dm.get('data_version')}, ожидается {data_version}; пересоберите publish_data.py --no-push --version {data_version}")
    dz = DATA_DIST / dm["asset"]
    if not dz.is_file():
        raise SystemExit(f"Нет data ZIP: {dz}")
    dist = DEFAULT_DIST
    dist.mkdir(parents=True, exist_ok=True)
    for f in dist.glob("*"):
        if f.is_file():
            f.unlink()
    shutil.copy2(jar, dist / jar.name)
    shutil.copy2(dz, dist / dz.name)
    shutil.copy2(dm_path, dist / "data-manifest.json")
    # Отчёт проверки/соответствие, если есть
    for name in ("README.md", "SPEC_COMPLIANCE.md", "LICENSE", "THIRD_PARTY_NOTICES.md"):
        p = CODE_REPO / name
        if p.is_file():
            shutil.copy2(p, dist / name)
    note = dist / "RELEASE_NOTES.md"
    note.write_text(f"""# SkyTranslate {mod_version}

Русская локализация Hypixel SkyBlock для Minecraft 26.3 (Fabric).

## Что нового

- **Настройки переделаны в стиле Skyblocker:** тёмное окно с карточками, вкладки «Основное», «Группы перевода», «Нейросеть», «Кэш», «Дополнительно», «О моде»; тумблеры и ползунки без лишних полос; переназначение клавиш прямо в меню.
- **«Группы перевода» — раскрывающееся дерево:** предметы (название, характеристики, описание, способности), чат (NPC, игроки, система), сущности (мобы, NPC), другое (меню других модов, названия контейнеров, босс-бар, таблички, локации). Выключенная группа отключает и ручные, и базовые переводы.
- **«Нейросеть»:** главный выключатель по умолчанию выключен (в том числе после обновления со старой версии); при включении — предупреждение о возможном плохом качестве. Ручные переводы из базы и уже сохранённый кэш работают и без него; новые строки переводятся после включения. Провайдеры Gemini (рекомендуется), Grok, ChatGPT, DeepSeek, OpenRouter и совместимый с OpenAI — у каждого свой адрес, модель, ключ, проверка подключения и статус. Общие параметры, очередь, лимиты и стиль `agents.md` — в «Глубокой настройке».
- **Исправлен список игроков (Tab):** третья колонка больше не разъезжается при включённом компактном списке SkyblockAddons; строки списка переводятся с сохранением цветов и ширины колонок.
- **Имена NPC больше не пропадают за стеной:** имена NPC-сущностей и голограмм переводятся отдельно от ников игроков.
- **Совместимость с Custom Scoreboard:** строки scoreboard переводятся; названия локаций остаются английскими, если выключена группа «Названия локаций».
- **Диалог с NPC:** в нейросеть отправляется весь накопленный контекст текущего NPC; вкладка «Чат» убрана, сообщения игроков — отдельный тумблер.
- **Обновления:** автообновления самого мода нет. Если на GitHub вышла новая версия, при каждом входе на Hypixel в чат приходит предупреждение со ссылкой. База переводов по-прежнему обновляется автоматически; кнопка «Обновить базу переводов» в «Кэше» скачивает свежий релиз базы с GitHub.
- **Кэш объединён с глоссарием:** редактор кэша, сразу под ним редактор глоссария и обновление базы; сводка и списки убраны.
- **Тексты:** убраны англицизмы и личные местоимения; ссылка на вики перенесена в благодарности.

## Установка

1. Minecraft 26.3, Fabric Loader 0.20.1+, Java 25, Fabric API 0.169.0+26.3.
2. Положить `{jar.name}` в папку `mods`.
3. F8 — настройки. После обновления со старой версии нейросетевой перевод выключен по умолчанию, а выбранный DeepSeek и его ключ сохранены: откройте «Нейросеть» → «Включить Нейросетевой перевод» (появится предупреждение о качестве) → подтвердите. Для нового поставщика: раскрыть карточку → вставить ключ → «Проверить подключение» → «Использовать» → включить тумблер. Без нейросети работают ручные переводы из базы и сохранённый кэш.
4. Зайти на SkyBlock и выполнить `/is` (приватный остров).

База: `{data_version}`. Подробности и ограничения — в README.
""", encoding="utf-8")
    # SHA256SUMS
    lines = []
    for f in sorted(dist.iterdir()):
        if f.is_file() and f.name != "SHA256SUMS":
            lines.append(f"{sha256_file(f)}  {f.name}")
    (dist / "SHA256SUMS").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Артефакты релиза: {dist}")
    for f in sorted(dist.iterdir()):
        if f.is_file():
            print(f"  {f.name} ({f.stat().st_size} байт)")
    return {"dist": dist, "jar": dist / jar.name, "data_zip": dist / dz.name, "data_manifest": dist / "data-manifest.json", "notes": dist / "RELEASE_NOTES.md", "data_version": data_version, "mod_version": mod_version}


def publish(args, mod_version: str, data_version: str, artifacts: dict) -> None:
    token = read_token()
    if not token:
        raise SystemExit("Токен GitHub не найден (~/.config/skytranslate/github_token или GITHUB_TOKEN). Запусти с --prepare-only или добавь токен.")
    env = askpass_env()

    print("=== Публикация кода ===")
    run(["git", "add", "-A"], cwd=CODE_REPO, env=env)
    st = run(["git", "status", "--porcelain"], cwd=CODE_REPO, env=env, check=False)
    if st.stdout.strip():
        run(["git", "-c", "user.name=ukimaka", "-c", "user.email=ukimaka@users.noreply.github.com", "commit", "-m", f"Release {mod_version}"], cwd=CODE_REPO, env=env)
    run(["git", "push", "origin", "main"], cwd=CODE_REPO, env=env)
    tag = f"v{mod_version}"
    run(["git", "tag", "-f", tag], cwd=CODE_REPO, env=env)
    run(["git", "push", "-f", "origin", tag], cwd=CODE_REPO, env=env)

    print("=== GitHub Release (код) ===")
    repo = args.repo
    body = artifacts["notes"].read_text(encoding="utf-8")
    payload = {
        "tag_name": tag,
        "target_commitish": "main",
        "name": f"SkyTranslate {mod_version}",
        "body": body,
        "draft": False,
        "prerelease": "alpha" in mod_version or "beta" in mod_version or "rc" in mod_version,
    }
    status, rel = api("GET", f"https://api.github.com/repos/{repo}/releases/tags/{tag}", token)
    if status == 404:
        status, rel = api("POST", f"https://api.github.com/repos/{repo}/releases", token, json.dumps(payload).encode("utf-8"))
    else:
        api("PATCH", f"https://api.github.com/repos/{repo}/releases/{rel['id']}", token, json.dumps(payload).encode("utf-8"))
    if status not in (200, 201) or not rel:
        raise SystemExit(f"GitHub release: HTTP {status}: {rel}")
    release_id = rel["id"]
    assets = [(artifacts["jar"], "application/java-archive"),
              (artifacts["data_zip"], "application/zip"),
              (artifacts["data_manifest"], "application/json"),
              (artifacts["dist"] / "SHA256SUMS", "text/plain")]
    status, existing = api("GET", f"https://api.github.com/repos/{repo}/releases/{release_id}/assets?per_page=100", token)
    if status == 200 and isinstance(existing, list):
        for a in existing:
            if any(a.get("name") == f.name for f, _ in assets):
                api("DELETE", f"https://api.github.com/repos/{repo}/releases/assets/{a['id']}", token)
    for path, ctype in assets:
        if not path.is_file():
            continue
        data = path.read_bytes()
        req = request.Request(f"https://uploads.github.com/repos/{repo}/releases/{release_id}/assets?name={path.name}", data=data, method="POST")
        req.add_header("Authorization", f"Bearer {token}")
        req.add_header("Accept", "application/vnd.github+json")
        req.add_header("Content-Type", ctype)
        req.add_header("User-Agent", "SkyTranslate-release/1.0")
        try:
            with request.urlopen(req, timeout=240) as resp:
                print(f"Загружен ассет {path.name}: HTTP {resp.status}")
        except error.HTTPError as e:
            raise SystemExit(f"Загрузка {path.name}: HTTP {e.code}: {e.read().decode('utf-8', 'replace')[:300]}")
    print(f"Релиз: https://github.com/{repo}/releases/tag/{tag}")


def main() -> int:
    ap = argparse.ArgumentParser(description="Релиз SkyTranslate (код + data)")
    ap.add_argument("--version", default=None, help="версия мода (по умолчанию mod_version из gradle.properties)")
    ap.add_argument("--data-version", default=None, help="версия базы (по умолчанию из data_snapshot/manifest.json)")
    ap.add_argument("--prepare-only", action="store_true", help="только собрать артефакты и SHA256SUMS, без сети")
    ap.add_argument("--skip-build", action="store_true")
    ap.add_argument("--skip-data", action="store_true", help="не публиковать data-релиз (уже опубликован)")
    ap.add_argument("--repo", default="ukimaka/SkyTranslate")
    args = ap.parse_args()
    mod_version = args.version or read_prop("mod_version", "0.1.0-alpha.8")
    if args.data_version:
        data_version = args.data_version
    else:
        dm = DATA_DIST / "manifest.json"
        data_version = str(json.loads(dm.read_text(encoding="utf-8")).get("data_version")) if dm.is_file() else "0"
    if args.prepare_only:
        artifacts = prepare(mod_version, data_version, args.skip_build)
        print("Готово (prepare-only). Для публикации: python3 tools/release_mod.py" + (" --skip-data" if args.skip_data else ""))
        return 0
    # Важно: сначала публикуем data-релиз (он пересобирает ZIP/manifest и data_snapshot),
    # и только потом готовим релизный набор и jar — иначе ассеты кода и data-релиза разойдутся по SHA.
    if not args.skip_data:
        print("=== Публикация data-релиза ===")
        run([sys.executable, str(HERE / "publish_data.py"), "--version", data_version], cwd=CODE_REPO, env=askpass_env())
    artifacts = prepare(mod_version, data_version, args.skip_build)
    publish(args, mod_version, data_version, artifacts)
    return 0


if __name__ == "__main__":
    sys.exit(main())
