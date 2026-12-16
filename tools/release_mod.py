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

- **Версия мода:** {mod_version}
- **База переводов:** {data_version} (`{dm['asset']}`, SHA-256 `{dm['sha256']}`)
- **Собрано:** {datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace('+00:00','Z')}

## Что нового в alpha.6

- **Названия эффектов в инвентаре переведены:** список активных эффектов (Поглощение, Ночное зрение II, Регенерация IX, Прыгучесть VI, Сила VIII…) больше не на английском. `MobEffectMixin` переводит `MobEffect.getDisplayName()` через `TranslationKind.UI`; для 39 ванильных эффектов берутся готовые названия из `ru_ru.json` (загрузчик ванильных имён расширен префиксом `effect.minecraft.*`, 2870 → 2909 названий), **без LLM-запросов и без токенов**. Неизвестные эффекты — через LLM и кэш; амплификатор (II, IX) остаётся римскими цифрами; Alt показывает оригинал.
- 54 теста, 0 падений.

## Что нового в alpha.5

- **Полный промпт короче:** контракт для тултипов/лоры/NPC/квестов 1 932 → 1 564 символа (системный промпт 2 002 → 1 634). Все правила сохранены, формулировки сжаты. Живой замер на «Ваших навыках»: 5-строчный тултип — **854–869 prompt** вместо 1 034; item_name отдельно — 300 prompt.
- **Контекст тултипа без дублей:** раньше в context повторялся весь lore (до 1 400 символов, в среднем 447), хотя те же строки уже в запросе. Теперь context — имя предмета + только непереведённые (базовые) строки: **40–47 символов**; prompt тултипа ещё −~100 токенов, качество перевода проверено (Taming LIII → Приручение LIII, George → Джорджа, Starlyn сохранены, иконки/числа/цвета на месте).
- **Батчинг чата подтверждён вживую:** 2 системных сообщения ушли одним запросом — **353 prompt** вместо ~650 двумя (items=2, sys=770) — −46%.
- 54 теста, 0 падений.

## Что нового в alpha.4

- **Компактный промпт для чата:** системные объявления и чат игроков переводятся средним контрактом (770 символов вместо 2 002; без правил про предметы/абзацы/вики). Живой замер: объявления входа `[MVP+] … slid into the lobby!` — **323–335 prompt + 17–30 completion** вместо 754 prompt (−56%).
- **Батчинг чата:** системные сообщения и чат игроков копятся 220 мс тишины (максимум 800 мс, до 12 строк) и уходят одним запросом. Пачка Watchdog/серия системных строк платит за системный промпт один раз; одиночные сообщения уходят через 220 мс. Политика покрыта тестами `ChatBatchPolicyTest`; NPC-реплики и квесты по-прежнему переводятся сразу с контекстом истории NPC.
- 54 теста, 0 падений.

## Что нового в alpha.3

- **Компактный промпт для коротких подписей:** имена предметов/мобов, заголовки меню, редкости, зачарования, локации и таблички переводятся с коротким контрактом — системный промпт 2 002 → 716 символов. В живом тесте: «Recipe Book» → «Книга рецептов» — 337 prompt + 14 completion (раньше заголовок меню стоил 788 prompt); имя моба — 297 prompt (раньше ~750).
- **Кэш Deep translate:** повторный H по тому же предмету/строке не тратит токены — «Из кэша (0 токенов)» (в живом тесте первый разбор Midas Sword: 1 588 prompt + 1 100 completion, повторный — 0). Кэш хранится отдельно (`deep|…`) и не подменяет обычные auto-переводы; кнопка «Повторить» обновляет разбор.
- **Проверено на физическом дисплее через CUA:** реальное окно Minecraft, приватный остров, тултипы, меню, Deep translate (H) и его кэш, `/skytranslate`.
- 50 тестов, 0 падений.

## Что нового в alpha.2

- **Стоимость LLM снижена примерно вдвое на запрос:** из системного промпта убран полный глоссарий (139 терминов, ~3,2 тыс. символов) — в запрос идут только термины, реально встреченные в тексте. Замер на приватном острове (10 минут): 27 запросов, 27 868 prompt + 2 361 completion токенов, 70 новых переводов; в среднем 1 032 prompt / 87 completion на запрос против 2 168 / 96 в прежнем 5-минутном тесте.
- **Динамические поверхности не пересчитываются:** в boss bar, sidebar, action bar, Tab, заголовках, именах предметов/мобов/меню малые числа 1–99 заменяются плейсхолдерами — таймеры и счётчики переиспользуют кэш (проверено тестом: смена «5 секунд» на «6 секунд» не вызывает LLM).
- **Не переводим лишнее:** чистые числа/символы, римские цифры и уже русский текст не уходят в LLM.
- **Ретраи только для строгих терминов:** повтор запроса из-за коротких слов («Ends in» → End, «/stats» → Stats) отключён; в замере такие ретраи съедали ~17% токенов.
- **Метрики:** каждый запрос пишется в таблицу `llm_requests` (виды, число строк, токены, размеры промпта/контекста, время) для контроля расходов.
- Исправления alpha.1: сохранение форматирования чата и тултипов, рабочее меню `/skytranslate`, декодирование manifest.json при автообновлении с GitHub.

## Установка

1. Minecraft 26.3, Fabric Loader 0.20.1+, Java 25, Fabric API 0.169.0+26.3.
2. Положить `{jar.name}` в `mods/`.
3. Запустить игру; F8 — настройки; F8 → «LLM-агент» — ключ и проверка подключения.
4. База обновляется сама из data-релиза `data-{data_version}` (SHA-256, бэкап, горячая замена).
5. Зайти на SkyBlock, выполнить `/is` (приватный остров).

## Проверка целостности

См. `SHA256SUMS`: jar, data ZIP, data-manifest.json.

## Ограничения alpha

См. `README.md` и `SPEC_COMPLIANCE.md`. Кратко: HOVER-режим чата игроков и таблички не проверены в бою/лобби;
сборка по роду/шаблонам из CSV не реализована (в данных нет рода/форм); RAG вместо tool-loop;
Deep translate не сохраняет auto; boss bar/action bar проверены на уровне кэша/тестов, но не в бою.
Стоимость указана по токенам DeepSeek из тестовой БД; расход самого агента/CUA в неё не входит.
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
    mod_version = args.version or read_prop("mod_version", "0.1.0-alpha.6")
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
