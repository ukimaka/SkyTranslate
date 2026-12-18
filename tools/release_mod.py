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

**Alpha 0.2 (0.2.0-alpha.1).** Прошлый релиз `0.1.0-alpha.11` сохранён — откатиться можно в любой момент.

- **Сообщения игроков снова уважают тумблер.** Hypixel-префиксы вида `[286] Σ [MVP+] Ник:` и личные `From/To …` теперь распознаются как сообщения игроков, а не системный чат; при выключенном тумблере они не переводятся и не отправляются в нейросеть, в том числе если тумблер выключили во время ожидания ответа.
- **Custom Scoreboard — отдельный тумблер.** В «Группах перевода» появился отдельный пункт «Custom Scoreboard»; старые конфигурации наследуют прежнее значение «Переводить меню других модов».
- **Свежие модели у провайдеров.** Gemini — `gemini-helium`, Grok — `grok-4.7`, ChatGPT — `gpt-6.3-astra`, DeepSeek — `deepseek-flash` (V4.1 Flash 1214), OpenRouter — `google/gemini-helium`. Старые дефолтные модели автоматически заменяются при первом запуске, выбранные вручную модели сохраняются.
- **Локальная нейросеть.** Новый провайдер «Локальная нейросеть (Ollama)»: `http://127.0.0.1:11434/v1`, модель `qwen3.5:9b`, ключ не нужен. Подходит Ollama, LM Studio и llama.cpp с OpenAI-совместимым API. Сам сервер и модель в комплект не входят: `ollama pull qwen3.5:9b`, затем `ollama serve`.
- **Простой и понятный язык.** Промпт (обычный и глубокий) запрещает книжные слова, канцеляризмы и громоздкие кальки вроде «развёртываемый», «рысканье», «тангаж»; смысл важнее дословности. Предпереведённые термины разрешено склонять по контексту — «Даёт +5 Удачи охотника», а не «Удача охотника».
- **Глубокий перевод согласован с тултипом.** В запрос передаётся уже принятое название предмета; промпт требует один и тот же вариант в первой строке, тексте и ТЕРМИНАХ; при расхождении выполняется одно повторение. Старый кэш глубокого перевода сброшен.
- **Исправлена полупереведённая способность эндермена.** Ошибка сопоставления цветов (`fillGapByRuns`) оставляла первую строку абзаца английской; теперь она устранена, а при любой ошибке стилей строка показывается по-русски с базовым стилем. Дополнительно работает дешёвый детектор оставшихся английских слов: смешанный ответ переспрашивается один раз, после чего не сохраняется.
- **Отступ у предметов с привязкой.** После строки `* Soulbound *` / `* Co-op Soulbound *` перед редкостью добавляется пустая строка — буква «Й» с краткой больше не касается строки «Привязано к кооперативу/душе» и не выглядит лишней белой буквой. Только для предметов с этим эффектом.
- **Кэш.** Автоматические переводы старой версии промпта (v3) и старый глубокий кэш очищаются при первом запуске, чтобы новые правила применились; ручные правки, база и глоссарий сохраняются.
- **База переводов** — `data-2026121817` (139 терминов, 692 способности), без изменений; обновляется автоматически или кнопкой «Обновить базу переводов».

## Установка

1. Minecraft 26.3, Fabric Loader 0.20.1+, Java 25, Fabric API 0.169.0+26.3.
2. Положить `{jar.name}` в папку `mods`.
3. F8 — настройки. Для нейросети: «Нейросеть» → раскрыть карточку поставщика → вставить ключ → «Проверить» → включить тумблер и подтвердить предупреждение о качестве. Без нейросети работают ручные переводы из базы и сохранённый кэш.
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
    mod_version = args.version or read_prop("mod_version", "0.2.0-alpha.1")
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
