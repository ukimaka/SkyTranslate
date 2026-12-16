#!/usr/bin/env python3
"""Merge the latest Hypixel SkyBlock official item resource into the local CSVs.

- updates data/items_official_api.csv
- updates data/catalog.csv
- regenerates data/items_by_category/*.csv
- writes a human-readable diff under data/update_YYYY-MM-DD/

The script is idempotent: new items are matched by id, existing translations are
preserved, and only changed official names are marked REVIEW when a translation
already exists.
"""

from __future__ import annotations

import argparse
import csv
import json
import re
import urllib.parse
import urllib.request
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path

API_URL = "https://api.hypixel.net/v2/resources/skyblock/items"
UA = "SkyTranslate/0.1 (+localisation database merge)"

CATEGORY_MAP = {
    "ACCESSORY": "Accessories",
    "HELMET": "Armor",
    "CHESTPLATE": "Armor",
    "LEGGINGS": "Armor",
    "BOOTS": "Armor",
    "SWORD": "Swords",
    "LONGSWORD": "Swords",
    "BOW": "Bow and Shortbows",
    "PET_ITEM": "Pet Items",
    "REFORGE_STONE": "Reforge Stones",
    "TRAVEL_SCROLL": "Travel Scrolls",
    "PORTAL": "Misc",
    "BAIT": "Consumables",
    "FISHING_ROD_PART": "Tools",
    "NECKLACE": "Equipment",
    "BELT": "Equipment",
    "CLOAK": "Equipment",
    "GLOVES": "Equipment",
    "BRACELET": "Equipment",
    "WAND": "Tools",
    "PICKAXE": "Tools",
    "SPADE": "Tools",
    "AXE": "Tools",
    "FARMING_TOOL": "Tools",
    "DRILL": "Tools",
    "SHEARS": "Tools",
    "FISHING_ROD": "Tools",
    "FISHING_NET": "Tools",
    "LASSO": "Tools",
    "VACUUM": "Tools",
    "GAUNTLET": "Equipment",
    "CHISEL": "Tools",
    "COSMETIC": "Cosmetics",
    "CARNIVAL_MASK": "Cosmetics",
    "MEMENTO": "Misc",
    "DUNGEON_PASS": "Dungeons",
    "CONSUMABLE": "Consumables",
    "SACK": "Sacks",
    "MUTATION": "Materials",
    "SALT": "Materials",
    "GARDEN_CHIP": "Skills",
    "ARROW": "Consumables",
    "ARROW_POISON": "Consumables",
    "BOOSTER": "Consumables",
    "CAPSULE": "Consumables",
    "DEPLOYABLE": "Misc",
    "TRAP": "Misc",
    "WATERING_CAN": "Misc",
    "PET": "Pets",
    "NONE": "Misc",
}


def fetch_api() -> dict:
    req = urllib.request.Request(API_URL, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=90) as r:
        return json.load(r)


def clean_description(value: str) -> str:
    if not value:
        return ""
    s = value.replace("\r\n", "\n").replace("\r", "\n")
    s = re.sub(r"%%[^%]+%%", "", s)
    s = re.sub(r"[ \t]+", " ", s)
    return s.strip()


def wiki_url(name: str) -> str:
    safe_name = "".join(ch for ch in name if not ("\ue000" <= ch <= "\uf8ff"))
    return "https://hypixelskyblock.minecraft.wiki/w/" + urllib.parse.quote(
        safe_name.replace(" ", "_"), safe=""
    )


def itemid(item: dict) -> str:
    material = (item.get("material") or "").lower()
    return f"minecraft:{material}" if material else ""


def choose_name(old: str, new: str) -> str:
    """Keep PUA star prefixes, avoid case-only typo regressions."""
    prefix = "".join(ch for ch in old if "\ue000" <= ch <= "\uf8ff")
    candidate = prefix + new if prefix and not new.startswith(prefix) else new
    if old.lower() == candidate.lower():
        return old
    if re.search(r"XIi$", candidate) and old.endswith("XII"):
        return old
    return candidate


def map_category(item: dict) -> tuple[str, bool]:
    """Return (catalog category, is_confident)."""
    cat = (item.get("category") or "").strip()
    name = item.get("name") or ""
    if cat in CATEGORY_MAP:
        return CATEGORY_MAP[cat], True
    if cat:
        return "Misc", False
    if item.get("generator") or "Minion" in name:
        return "Minions", True
    if item.get("furniture") or name.startswith("Penguin "):
        return "Furniture & Blocks", True
    if name.startswith("Box of ") and name.endswith("Bait"):
        return "Consumables", True
    if name.endswith("Legacy Disc"):
        return "Music Discs", True
    if name == "Accessory Enrichment":
        return "Accessories", True
    if name in {"Trade Token", "Anomaly Detector", "Rusty's Minecart"}:
        return "Misc", True
    if name.startswith("Block of "):
        return "Materials", True
    # Material-like names with no API category.
    if re.match(r"^(Raw |Enchanted |Copper |Sven |Inferno |Voidgloom |Tarantula |Revenant )", name):
        return "Materials", True
    if name.endswith((
        " Ingot", " Ore", " Block", " Fragment", " Chunk", " Engine", " Heart",
        " Scale", " Scute", " Skull", " Catalyst", " Gift", " Tuning", " Brain",
        " Spirit", " Eye", " Business", " Air", " Promotion", " Sucker", " Puddle",
    )):
        return "Materials", True
    if "Golemheart" in name:
        return "Materials", True
    if name == "Soul of the Omega":
        return "Materials", True
    # Most remaining unnamed-category items are resources, drops or minion parts.
    return "Materials", False


def read_csv(path: Path) -> tuple[list[str], list[dict[str, str]]]:
    with path.open(encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f)
        return list(reader.fieldnames or []), list(reader)


def write_csv(path: Path, fields: list[str], rows: list[dict[str, str]]) -> None:
    with path.open("w", encoding="utf-8", newline="") as f:
        writer = csv.DictWriter(
            f, fieldnames=fields, lineterminator="\r\n", quoting=csv.QUOTE_MINIMAL
        )
        writer.writeheader()
        writer.writerows(rows)


def category_filenames(data_dir: Path) -> dict[str, str]:
    mapping: dict[str, str] = {}
    folder = data_dir / "items_by_category"
    if not folder.exists():
        return mapping
    for path in sorted(folder.glob("*.csv")):
        try:
            with path.open(encoding="utf-8-sig", newline="") as f:
                row = next(csv.DictReader(f), None)
        except Exception:
            row = None
        if row and row.get("category"):
            mapping[row["category"]] = path.name
    return mapping


def slugify_category(category: str) -> str:
    s = category.lower()
    s = s.replace("&", "and").replace("/", "-")
    s = re.sub(r"[^a-z0-9]+", "-", s)
    return s.strip("-") + ".csv"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--api-json", type=Path, help="Use a saved API JSON instead of fetching")
    parser.add_argument("--data-dir", type=Path, default=Path("data"))
    parser.add_argument("--report-dir", type=Path, default=None)
    args = parser.parse_args()

    data_dir: Path = args.data_dir
    report_dir = args.report_dir or data_dir / "update_2026-12-08"
    report_dir.mkdir(parents=True, exist_ok=True)

    payload = json.loads(args.api_json.read_text(encoding="utf-8")) if args.api_json else fetch_api()
    items = payload["items"]
    api_by = {x["id"]: x for x in items}

    api_fields, api_rows = read_csv(data_dir / "items_official_api.csv")
    cat_fields, cat_rows = read_csv(data_dir / "catalog.csv")
    old_api_by = {r["id"]: r for r in api_rows}
    old_cat_by = {r["id"]: r for r in cat_rows}

    added: list[dict[str, str]] = []
    changed_api: list[dict[str, str]] = []
    changed_cat: list[dict[str, str]] = []

    # Update existing API rows.
    for row in api_rows:
        item = api_by.get(row["id"])
        if not item:
            continue
        old_name = row["name_en"]
        new_name = choose_name(old_name, item.get("name", ""))
        if new_name != old_name:
            row["name_en"] = new_name
            if row.get("ru_name", "").strip():
                row["name_status"] = "REVIEW"
            row["wiki_url"] = wiki_url(new_name)
            changed_api.append({
                "id": row["id"],
                "old_name": old_name,
                "new_name": new_name,
                "ru_name": row.get("ru_name", ""),
                "name_status": row.get("name_status", ""),
            })
        row["category"] = item.get("category") or ""
        row["tier"] = item.get("tier") or ""
        if not row.get("lore_en", "").strip() and item.get("description"):
            row["lore_en"] = clean_description(item["description"])
            row["lore_status"] = "TODO"
        if not row.get("wiki_url"):
            row["wiki_url"] = wiki_url(row["name_en"])

    # Add new API rows.
    for item in items:
        if item["id"] in old_api_by:
            continue
        base_id = item["id"][len("STARRED_"):] if item["id"].startswith("STARRED_") else ""
        base_row = old_api_by.get(base_id) or old_cat_by.get(base_id)
        ru_name = base_row.get("ru_name", "") if base_row else ""
        name_status = base_row.get("name_status", "TODO") if ru_name else "TODO"
        desc = clean_description(item.get("description", ""))
        row = {
            "id": item["id"],
            "name_en": item.get("name", ""),
            "kind": "item",
            "category": item.get("category") or "",
            "tier": item.get("tier") or "",
            "ru_name": ru_name,
            "name_status": name_status,
            "lore_en": desc,
            "ru_lore": "",
            "lore_status": "TODO" if desc else "",
            "wiki_url": wiki_url(item.get("name", "")),
        }
        api_rows.append(row)

    # Update existing catalog rows.
    for row in cat_rows:
        item = api_by.get(row["id"])
        if not item:
            continue
        old_name = row["name_en"]
        new_name = choose_name(old_name, item.get("name", ""))
        if new_name != old_name:
            row["name_en"] = new_name
            if row.get("ru_name", "").strip():
                row["name_status"] = "REVIEW"
            if row.get("wiki_url"):
                row["wiki_url"] = wiki_url(new_name)
            changed_cat.append({
                "id": row["id"],
                "old_name": old_name,
                "new_name": new_name,
                "old_tier": row.get("tier", ""),
                "new_tier": item.get("tier", ""),
                "ru_name": row.get("ru_name", ""),
                "name_status": row.get("name_status", ""),
            })
        row["tier"] = item.get("tier") or row.get("tier", "")
        if not row.get("itemid", "").strip() and itemid(item):
            row["itemid"] = itemid(item)
        if not row.get("lore_en", "").strip() and item.get("description"):
            row["lore_en"] = clean_description(item["description"])
            row["lore_status"] = "TODO"
        if not row.get("wiki_url"):
            row["wiki_url"] = wiki_url(row["name_en"])

    # Add new catalog rows.
    for item in items:
        if item["id"] in old_cat_by:
            continue
        category, confident = map_category(item)
        base_id = item["id"][len("STARRED_"):] if item["id"].startswith("STARRED_") else ""
        base_row = old_cat_by.get(base_id) or old_api_by.get(base_id)
        ru_name = base_row.get("ru_name", "") if base_row else ""
        name_status = base_row.get("name_status", "NONE") if ru_name else "NONE"
        tags = ["new_2026_12_08"]
        if item["id"].startswith("STARRED_"):
            tags.append("starred")
        if item.get("generator"):
            tags.append("generator")
        if not confident:
            tags.append("needs_category")
        desc = clean_description(item.get("description", ""))
        row = {
            "id": item["id"],
            "base_id": item["id"],
            "name_en": item.get("name", ""),
            "kind": "item",
            "category": category,
            "tags": ",".join(tags),
            "variants": "1",
            "tier": item.get("tier") or "",
            "itemid": itemid(item),
            "ru_name": ru_name,
            "name_status": name_status,
            "lore_en": desc,
            "ru_lore": "",
            "lore_status": "TODO" if desc else "",
            "wiki_url": wiki_url(item.get("name", "")),
            "source": "api",
        }
        cat_rows.append(row)

    # Sort the official API file by id, as before.
    api_rows.sort(key=lambda r: r["id"])
    write_csv(data_dir / "items_official_api.csv", api_fields, api_rows)
    write_csv(data_dir / "catalog.csv", cat_fields, cat_rows)

    # Regenerate category files from the updated catalog.
    by_category: dict[str, list[dict[str, str]]] = defaultdict(list)
    for row in cat_rows:
        by_category[row.get("category", "")].append(row)
    filenames = category_filenames(data_dir)
    cat_folder = data_dir / "items_by_category"
    cat_folder.mkdir(exist_ok=True)
    for category, rows in by_category.items():
        if not category:
            continue
        filename = filenames.get(category) or slugify_category(category)
        write_csv(cat_folder / filename, cat_fields, rows)

    # Reports.
    with (report_dir / "added_items.csv").open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, lineterminator="\r\n")
        w.writerow(["id", "name_en", "api_category", "catalog_category", "tier", "generator", "description"])
        for item in items:
            if item["id"] in old_api_by:
                continue
            category, _ = map_category(item)
            w.writerow([
                item["id"],
                item.get("name", ""),
                item.get("category", ""),
                category,
                item.get("tier", ""),
                item.get("generator", ""),
                clean_description(item.get("description", "")),
            ])
    with (report_dir / "changed_names_api.csv").open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["id", "old_name", "new_name", "ru_name", "name_status"], lineterminator="\r\n")
        w.writeheader()
        w.writerows(changed_api)
    with (report_dir / "changed_names_catalog.csv").open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["id", "old_name", "new_name", "old_tier", "new_tier", "ru_name", "name_status"], lineterminator="\r\n")
        w.writeheader()
        w.writerows(changed_cat)

    removed = sorted(set(old_api_by) - set(api_by))
    with (report_dir / "removed_items.csv").open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, lineterminator="\r\n")
        w.writerow(["id", "name_en"])
        for i in removed:
            w.writerow([i, old_api_by[i]["name_en"]])

    added_rows = [i for i in items if i["id"] not in old_api_by]
    add_categories = Counter(map_category(i)[0] for i in added_rows)
    summary = f"""# Hypixel update merge — {datetime.now(timezone.utc).strftime('%Y-%m-%d %H:%M UTC')}

API `lastUpdated`: `{payload.get('lastUpdated')}`

## Counts

- old API items: {len(old_api_by)}
- new API items: {len(api_by)}
- added: {len(added_rows)}
- removed: {len(removed)}
- changed API names: {len(changed_api)}
- changed catalog names: {len(changed_cat)}

## Added by catalog category

"""
    for category, count in add_categories.most_common():
        summary += f"- {category}: {count}\n"
    summary += """
## Files

- `added_items.csv` — all new items with API and catalog categories;
- `changed_names_api.csv` — renamed rows in `items_official_api.csv`;
- `changed_names_catalog.csv` — renamed rows in `catalog.csv`;
- `removed_items.csv` — IDs missing from the new API (currently none).

Translations are preserved. If a renamed item already had `ru_name`, its status is set to `REVIEW`.
New items without a confident category are tagged `needs_category` in `catalog.csv`.
"""
    (report_dir / "summary.md").write_text(summary, encoding="utf-8")

    print(f"API items: {len(old_api_by)} -> {len(api_by)} (+{len(added_rows)})")
    print(f"Catalog rows: {len(old_cat_by)} -> {len(cat_rows)}")
    print(f"Changed names: API {len(changed_api)}, catalog {len(changed_cat)}")
    print(f"Report: {report_dir}")
    print("Added by category:", dict(add_categories))


if __name__ == "__main__":
    main()
