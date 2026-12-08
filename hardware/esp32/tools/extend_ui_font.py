#!/usr/bin/env python3
"""Append missing UI glyphs on macOS using the bundled font and CoreText (no packages)."""
# SPDX-License-Identifier: GPL-3.0-or-later
import json
import re
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
font = ROOT / "ui/fonts/airlock_chinese_16.c"
source = font.read_text()
pattern = r"unicode_list_1\[\] = \{(.*?)\n\};"
match = re.search(pattern, source, re.S)
points = [int(v, 16) + 161 for v in re.findall(r"0x([0-9a-f]+)", match[1])]
required = set("".join(p.read_text() for p in (ROOT / "ui/locales").glob("*.json")))
missing = "".join(sorted(c for c in required if ord(c) > 126 and ord(c) not in points))
if not missing:
    print("All UI glyphs are present")
    raise SystemExit(0)
with tempfile.TemporaryDirectory(prefix="bjj-font-") as temporary:
    data = Path(temporary) / "glyphs.json"
    subprocess.run(["swift", "-module-cache-path", str(Path(temporary) / "cache"),
                    str(Path(__file__).with_name("render_font_glyphs.swift")),
                    str(ROOT.parent / "ui/font/font.ttc"), missing, str(data)], check=True)
    glyphs = json.loads(data.read_text())
bitmap = re.search(r"glyph_bitmap\[\] = \{(.*?)\n\};", source, re.S)
raw = re.sub(r"/\*.*?\*/", "", bitmap[1], flags=re.S)
offset = len(re.findall(r"0x[0-9a-f]+", raw))
descriptors = re.search(r"glyph_dsc\[\] = \{(.*?)\n\};", source, re.S)
rows = re.findall(r"\{\.bitmap_index.*?\}", descriptors[1])
assert len(rows) == 96 + len(points)
by_point = dict(zip(points, rows[96:]))
additions = []
for glyph in glyphs:
    point = glyph.pop("codepoint")
    # LVGL's uncompressed 4bpp bitmap is packed continuously, high nibble first.
    pixels = [(v * 15 + 127) // 255 for v in glyph.pop("pixels")]
    if len(pixels) % 2:
        pixels.append(0)
    packed = [(pixels[i] << 4) | pixels[i + 1] for i in range(0, len(pixels), 2)]
    additions.append(f"\n    /* U+{point:04X} CoreText: bundled WenQuanYi Zen Hei */\n    "
                     + ", ".join(hex(v) for v in packed) + ",\n")
    by_point[point] = "{" + ", ".join(f".{k} = {v}" for k, v in
                                     {"bitmap_index": offset, **glyph}.items()) + "}"
    offset += len(packed)
body = bitmap[1].rstrip().rstrip(",") + ",\n" + "".join(additions)
source = source[:bitmap.start(1)] + body + source[bitmap.end(1):]
ordered = sorted(by_point)
body = "\n    " + ",\n    ".join(rows[:96] + [by_point[p] for p in ordered]) + ","
source = re.sub(r"(glyph_dsc\[\] = \{).*?(\n\};)", lambda m: m[1] + body + m[2], source, flags=re.S)
body = "".join("\n    " + ", ".join(hex(p - 161) for p in ordered[i:i + 8]) + ","
               for i in range(0, len(ordered), 8)).rstrip(",")
source = re.sub(pattern, lambda m: "unicode_list_1[] = {" + body + "\n};", source, flags=re.S)
source = source.replace(f".list_length = {len(points)},", f".list_length = {len(ordered)},")
font.write_text(source)
print("Added UI glyphs:", missing)
