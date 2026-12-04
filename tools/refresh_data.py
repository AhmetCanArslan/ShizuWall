import argparse
import json
import os
import sys
import urllib.request

ASSETS = os.path.join("app", "src", "main", "assets")
EXODUS_API = "https://reports.exodus-privacy.eu.org/api/trackers"
UAD_URL = "https://raw.githubusercontent.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation/main/resources/assets/uad_lists.json"
UAD_LEVELS = ["Recommended", "Advanced", "Expert", "Unsafe"]


def fetch(url):
    with urllib.request.urlopen(url, timeout=60) as response:
        if response.status != 200:
            sys.exit("HTTP %s from %s" % (response.status, url))
        return json.load(response)


def split_signature(raw):
    return sorted({s.strip().strip(".") for s in (raw or "").split("|") if len(s.strip().strip(".")) > 3})


def trackers():
    out = []
    for entry in fetch(EXODUS_API)["trackers"].values():
        signatures = split_signature(entry.get("code_signature"))
        if signatures:
            out.append({
                "id": entry["id"],
                "name": entry["name"],
                "categories": sorted(entry.get("categories") or []),
                "website": entry.get("website") or "",
                "signatures": signatures,
            })
    out.sort(key=lambda t: t["id"])
    return {
        "version": 1,
        "source": EXODUS_API,
        "license": "ODbL-1.0",
        "license_url": "https://opendatacommons.org/licenses/odbl/1-0/",
        "attribution": "Tracker definitions derived from the Exodus Privacy database, "
                       "licensed under ODbL v1.0. https://exodus-privacy.eu.org/",
        "trackers": out,
    }


def uad():
    raw = fetch(UAD_URL)
    return {
        "source": UAD_URL,
        "license": "GPL-3.0",
        "attribution": "Universal Android Debloater Next Generation, "
                       "https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation",
        "packages": {
            pkg: [UAD_LEVELS.index(entry["removal"]), (entry.get("description") or "").strip()]
            for pkg, entry in sorted(raw.items())
            if entry.get("removal") in UAD_LEVELS
        },
    }


def items(payload):
    if "trackers" in payload:
        return {str(t["id"]): t for t in payload["trackers"]}
    return payload["packages"]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true", help="report changes without writing")
    args = parser.parse_args()
    if not os.path.isdir(ASSETS):
        sys.exit("run me from the repo root")

    for name, build in (("trackers.json", trackers), ("uad.json", uad)):
        path = os.path.join(ASSETS, name)
        old = {}
        if os.path.isfile(path):
            with open(path, encoding="utf-8") as f:
                old = items(json.load(f))
        payload = build()
        new = items(payload)
        changed = sum(1 for k in set(old) & set(new) if old[k] != new[k])
        print("%s: %d entries, +%d -%d ~%d" % (name, len(new), len(set(new) - set(old)), len(set(old) - set(new)), changed))
        if args.dry_run or old == new:
            continue
        with open(path, "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))
        print("  wrote %s" % path)


if __name__ == "__main__":
    main()
