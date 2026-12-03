"""Generate the shared pixel glyphs used by chat, text fields and emoji pickers.

Run with Python 3; no dependencies. Larger vanilla symbols keep their own glyphs.
"""
import json
from pathlib import Path
import struct
import zlib

GLYPHS = {
    0x263A: ["..####..", ".#....#.", "#.#..#.#", "#......#", "#.#..#.#", "#..##..#", ".#....#.", "..####.."],
    0x2639: ["..####..", ".#....#.", "#.#..#.#", "#......#", "#..##..#", "#.#..#.#", ".#....#.", "..####.."],
    0x2665: [".##...##.", "####.####", "#########", ".#######.", "..#####..", "...###...", "....#...."],
    0x2600: ["#..#..#", ".#...#.", "..###..", "#.###.#", "..###..", ".#...#.", "#..#..#"],
    0x2601: ["...##....", "..####...", "######.#.", "#########", "########.", ".######.."],
    0x2602: ["...#...", "..###..", ".#####.", "#######", "...#...", "...#...", ".#.#...", "..#...."],
    0x26A1: [".....#..", "....#...", "...#....", "..#####.", ".#####..", "....#...", "...#....", "..#....."],
    0x266A: ["...##.", "...###", "...#.#", "...#..", "...#..", ".###..", "####..", ".##..."],
    0x266B: ["...####", "...#..#", "...#..#", "...#..#", "...#.##", ".###.##", "####...", ".##...."],
    0x2713: [".......##", "......###", ".....###.", "##..###..", ".#####...", "..###....", "...#....."],
}


def chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))


def main():
    root = Path(__file__).resolve().parents[1] / "src/client/resources/assets"
    tile = 9
    width, height = tile * len(GLYPHS), tile
    pixels = bytearray(width * height * 4)
    for index, rows in enumerate(GLYPHS.values()):
        assert len(rows) <= tile and len({len(row) for row in rows}) == 1
        assert len(rows[0]) <= tile
        top = (tile - len(rows)) // 2
        for y, row in enumerate(rows):
            for x, pixel in enumerate(row):
                assert pixel in ".#"
                if pixel == "#":
                    offset = ((top + y) * width + index * tile + x) * 4
                    pixels[offset:offset + 4] = b"\xff\xff\xff\xff"
    scanlines = b"".join(b"\0" + pixels[y * width * 4:(y + 1) * width * 4] for y in range(height))
    png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(scanlines)) + chunk(b"IEND", b""))
    texture = root / "dm_messenger/textures/font/emoji.png"
    texture.parent.mkdir(parents=True, exist_ok=True)
    texture.write_bytes(png)
    font = {"providers": [{"type": "bitmap", "file": "dm_messenger:font/emoji.png",
                           "ascent": 8, "height": tile,
                           "chars": ["".join(chr(code) for code in GLYPHS)]}]}
    # Font providers merge with vanilla resources; other characters remain intact.
    for name in ("default", "uniform"):
        target = root / f"minecraft/font/{name}.json"
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(json.dumps(font, ensure_ascii=True, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
