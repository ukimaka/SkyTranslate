#!/usr/bin/env python3
"""Local review server: edit a review CSV in the browser and save it in place.

Usage:
    python3 tools/review_server.py data/ability_names_draft.csv \
        --title "SkyTranslate — калибровка способностей" \
        --subtitle "43 черновика с контекстом из Hypixel SkyBlock Wiki" \
        --columns "name_en,ru_draft,alternatives,status,flags,wiki_context,notes,review,wiki_url"

Then open http://127.0.0.1:8765/ .

The page is generated from the CSV on every GET, so after saving the browser
shows exactly what is in the file. Only `ru_draft`, `term_ru`, `status` and
`review` can be changed; all other columns are preserved.
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import secrets
import sys
import tempfile
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

sys.path.insert(0, str(Path(__file__).resolve().parent))
from render_review import build_html  # noqa: E402


EDITABLE_COLUMNS = {"ru_draft", "term_ru", "status", "review"}


class ReviewHandler(BaseHTTPRequestHandler):
    csv_path: Path
    token: str
    title: str
    subtitle: str
    columns: list[str] | None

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

    def do_GET(self) -> None:
        if urlparse(self.path).path not in ("/", "/index.html"):
            self._send(404, b"Not found", "text/plain; charset=utf-8")
            return
        with self.csv_path.open(encoding="utf-8-sig", newline="") as f:
            rows = list(csv.DictReader(f))
        page = build_html(
            rows,
            title=self.title,
            subtitle=self.subtitle,
            columns=self.columns,
            editable=True,
            save_token=self.token,
            filename=self.csv_path.name,
        )
        self._send(200, page.encode("utf-8"), "text/html; charset=utf-8")

    def do_POST(self) -> None:
        if urlparse(self.path).path != "/save":
            self._send(404, b"Not found", "text/plain; charset=utf-8")
            return
        if self.headers.get("X-Review-Token") != self.token:
            self._json(403, {"ok": False, "error": "bad token"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            payload = json.loads(self.rfile.read(length) or b"{}")
            incoming_rows = payload.get("rows", [])
            if not isinstance(incoming_rows, list):
                raise ValueError("rows must be a list")
        except Exception as exc:
            self._json(400, {"ok": False, "error": str(exc)})
            return

        try:
            with self.csv_path.open(encoding="utf-8-sig", newline="") as f:
                reader = csv.DictReader(f)
                fieldnames = reader.fieldnames or []
                rows = list(reader)

            if not fieldnames:
                raise ValueError("CSV has no header")

            key_column = payload.get("key_column") or (
                "name_en" if "name_en" in fieldnames
                else "term_en" if "term_en" in fieldnames
                else fieldnames[0]
            )
            if key_column not in fieldnames:
                raise ValueError(f"unknown key column: {key_column}")

            by_key = {row.get(key_column, ""): row for row in rows}
            changed = 0
            for index, incoming in enumerate(incoming_rows):
                if not isinstance(incoming, dict):
                    continue
                key = incoming.get(key_column, "")
                target = None
                if 0 <= index < len(rows) and rows[index].get(key_column, "") == key:
                    target = rows[index]
                if target is None:
                    target = by_key.get(key)
                if target is None:
                    continue
                for column in EDITABLE_COLUMNS:
                    if column in fieldnames and column in incoming:
                        new_value = incoming[column]
                        if not isinstance(new_value, str):
                            new_value = "" if new_value is None else str(new_value)
                        if target.get(column, "") != new_value:
                            target[column] = new_value
                            changed += 1

            fd, tmp_name = tempfile.mkstemp(
                prefix=self.csv_path.name + ".",
                suffix=".tmp",
                dir=str(self.csv_path.parent),
            )
            os.close(fd)
            try:
                with open(tmp_name, "w", encoding="utf-8", newline="") as f:
                    writer = csv.DictWriter(
                        f,
                        fieldnames=fieldnames,
                        lineterminator="\r\n",
                        quoting=csv.QUOTE_MINIMAL,
                    )
                    writer.writeheader()
                    writer.writerows(rows)
                os.replace(tmp_name, self.csv_path)
            finally:
                if os.path.exists(tmp_name):
                    os.unlink(tmp_name)

            self._json(200, {"ok": True, "saved": len(rows), "changed_cells": changed})
        except Exception as exc:
            self._json(500, {"ok": False, "error": str(exc)})

    def log_message(self, fmt: str, *args: object) -> None:
        sys.stdout.write("[review] " + (fmt % args) + "\n")
        sys.stdout.flush()


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv_path", help="Review CSV to edit")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--title", default="SkyTranslate — review")
    parser.add_argument("--subtitle", default="")
    parser.add_argument("--columns", default="")
    parser.add_argument("--no-browser", action="store_true", help="Do not open the browser")
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    csv_path = Path(args.csv_path).resolve()
    if not csv_path.is_file():
        raise SystemExit(f"CSV not found: {csv_path}")

    with csv_path.open(encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f)
        if not reader.fieldnames:
            raise SystemExit("CSV has no header")
        fieldnames = reader.fieldnames

    columns = [c.strip() for c in args.columns.split(",") if c.strip()] or None
    if columns:
        missing = [c for c in columns if c not in fieldnames]
        if missing:
            raise SystemExit(f"Unknown columns: {', '.join(missing)}")

    ReviewHandler.csv_path = csv_path
    ReviewHandler.token = secrets.token_urlsafe(24)
    ReviewHandler.title = args.title
    ReviewHandler.subtitle = args.subtitle
    ReviewHandler.columns = columns

    server = ThreadingHTTPServer((args.host, args.port), ReviewHandler)
    url = f"http://{args.host}:{args.port}/"
    print(f"Review server: {url}")
    print(f"CSV: {csv_path}")
    print("Ctrl+C to stop.")
    if not args.no_browser:
        try:
            webbrowser.open(url)
        except Exception:
            pass
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nStopping.")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
