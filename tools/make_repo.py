"""Write repo.json and plugins.json for the CloudStream repository URL.

The plugin URL points to the GitHub release asset for --tag (by default,
v<manifest version>). Run this after the final build and upload exactly this
dist/NRTV.cs3 to that release, otherwise CloudStream rejects the hash.
"""
import argparse
import hashlib
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OWNER_REPO = "nuriodaci/nrtv-cs3"
RAW = f"https://raw.githubusercontent.com/{OWNER_REPO}/main"
ICON = f"{RAW}/output/imagegen/nrtv.png"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", help="GitHub release tag, e.g. v8.1 (default: v<manifest version>)")
    args = parser.parse_args()
    manifest = json.loads((ROOT / "manifest.json").read_text(encoding="utf-8"))
    package = ROOT / "dist" / "NRTV.cs3"
    data = package.read_bytes()
    version = manifest["version"]
    tag = args.tag if args.tag is not None else f"v{version}"
    if not re.fullmatch(r"v[0-9]+(?:\.[0-9]+)*", tag):
        parser.error("--tag must be a version tag, e.g. v9 or v8.1")
    plugins = [{
        "url": f"https://github.com/{OWNER_REPO}/releases/download/{tag}/NRTV.cs3",
        "status": 1,
        "version": version,
        "apiVersion": 1,
        "name": manifest["name"],
        "internalName": manifest["name"],
        "authors": ["nuriodaci"],
        "description": "Canlı TV kanalları",
        "repositoryUrl": f"https://github.com/{OWNER_REPO}",
        "language": "tr",
        "tvTypes": ["Live"],
        "iconUrl": ICON,
        "fileSize": len(data),
        "fileHash": "sha256-" + hashlib.sha256(data).hexdigest(),
    }]
    repo = {
        "name": "NRTV",
        "description": "NRTV CloudStream eklentisi",
        "manifestVersion": 1,
        "iconUrl": ICON,
        "pluginLists": [f"{RAW}/plugins.json"],
    }
    for name, value in (("plugins.json", plugins), ("repo.json", repo)):
        (ROOT / name).write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
    print(f"{tag} {plugins[0]['fileHash']} ({len(data)} bytes)")


if __name__ == "__main__":
    main()
