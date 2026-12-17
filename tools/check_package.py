"""Verify a local NRTV.cs3 archive without loading it or accessing the network."""
import hashlib
import json
from pathlib import Path
import struct
import sys
import zipfile
import zlib

ROOT = Path(__file__).resolve().parents[1]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def verify(path):
    expected = json.loads((ROOT / "manifest.json").read_text(encoding="utf-8"))
    with zipfile.ZipFile(path) as archive:
        require(sorted(archive.namelist()) == ["classes.dex", "manifest.json"], "Unexpected archive entries")
        require(all(item.file_size <= 16 * 1024 * 1024 for item in archive.infolist()), "Unexpected entry size")
        require(json.loads(archive.read("manifest.json")) == expected, "Manifest mismatch")
        dex = archive.read("classes.dex")

    require(len(dex) >= 112 and dex.startswith(b"dex\n"), "Invalid DEX header")
    require(struct.unpack_from("<I", dex, 32)[0] == len(dex), "Wrong DEX size")
    require(struct.unpack_from("<I", dex, 8)[0] == zlib.adler32(dex[12:]), "DEX checksum mismatch")
    require(dex[12:32] == hashlib.sha1(dex[32:]).digest(), "DEX digest mismatch")

    # Resolve class_def -> type_id -> string_id, not just a string in a method.
    def table(offset, stride):
        count, start = struct.unpack_from("<II", dex, offset)
        require(start + count * stride <= len(dex), "Table outside DEX")
        return [struct.unpack_from("<I", dex, start + i * stride)[0] for i in range(count)]

    strings = table(56, 4)
    types = table(64, 4)
    classes = table(96, 32)
    entry = ("L" + expected["pluginClassName"].replace(".", "/") + ";").encode("ascii")
    found = False
    for index in classes:
        pos = strings[types[index]]
        while dex[pos] & 128:  # skip the ULEB128 length
            pos += 1
        if dex.startswith(entry + b"\0", pos + 1):
            found = True
            break
    require(found, "Entry class not defined in DEX")
    require(not any(name in dex for name in (b"android/webkit/WebView", b"WebAssembly", b"evaluateJavascript")), "Unexpected browser dependency")
    print(f"OK: {expected['name']} v{expected['version']} | {len(classes)} classes")
    print("SHA-256:", hashlib.sha256(path.read_bytes()).hexdigest())


if __name__ == "__main__":
    try:
        verify(Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "dist/NRTV.cs3")
    except (ValueError, KeyError, IndexError, OSError, zipfile.BadZipFile, struct.error) as error:
        sys.exit(f"FAIL: {error}")
