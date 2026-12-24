#!/usr/bin/env python3
"""Generate the real cat test fixture in src/cat_images.h.

Source photo: Pexels photo 2071882 by Wojciech Kumpicki,
https://www.pexels.com/photo/2071882/ (Pexels License,
https://www.pexels.com/license/). The 1862x2804 original was cropped to the
cat's face at (250,250)-(1750,1750), resized to 48x48 and quantized to the
60-color palette below. The quantized map is stored inline so regeneration
needs only the Python standard library. Re-run from tools/protocol-showcase:

    python3 scripts/gen_cat_images.py
"""
import struct
import zlib
from pathlib import Path

CAT_PALETTE = [
    (45, 49, 47, 255),
    (46, 49, 48, 255),
    (47, 50, 48, 255),
    (47, 48, 47, 255),
    (47, 51, 50, 255),
    (50, 51, 49, 255),
    (51, 54, 52, 255),
    (51, 55, 53, 255),
    (52, 57, 54, 255),
    (48, 53, 51, 255),
    (42, 43, 41, 255),
    (44, 46, 45, 255),
    (47, 52, 50, 255),
    (48, 54, 52, 255),
    (119, 109, 92, 255),
    (132, 122, 103, 255),
    (100, 92, 77, 255),
    (43, 46, 45, 255),
    (110, 99, 81, 255),
    (141, 129, 101, 255),
    (130, 115, 92, 255),
    (164, 148, 119, 255),
    (105, 91, 71, 255),
    (40, 42, 41, 255),
    (62, 60, 53, 255),
    (97, 86, 67, 255),
    (74, 58, 42, 255),
    (123, 112, 93, 255),
    (136, 115, 87, 255),
    (79, 70, 55, 255),
    (41, 44, 43, 255),
    (80, 74, 62, 255),
    (77, 66, 50, 255),
    (112, 103, 84, 255),
    (116, 92, 68, 255),
    (96, 82, 63, 255),
    (126, 116, 98, 255),
    (108, 92, 72, 255),
    (123, 103, 77, 255),
    (39, 40, 39, 255),
    (116, 102, 81, 255),
    (87, 73, 55, 255),
    (89, 82, 67, 255),
    (155, 145, 124, 255),
    (151, 133, 104, 255),
    (141, 132, 113, 255),
    (123, 109, 83, 255),
    (38, 37, 33, 255),
    (90, 77, 59, 255),
    (29, 30, 29, 255),
    (140, 123, 98, 255),
    (60, 52, 40, 255),
    (51, 44, 34, 255),
    (170, 158, 134, 255),
    (152, 139, 114, 255),
    (22, 22, 21, 255),
    (193, 183, 160, 255),
    (39, 31, 22, 255),
    (19, 20, 19, 255),
    (14, 13, 12, 255),
]

CAT_MAP = [
    "001223302224556666677777788778878888888888888888",
    "211233222444496496667777777767788887888878887788",
    "014232566965449466596776677666677888867878887788",
    "3220323A3B659C66966956666786D6786777766D78878888",
    "3122203EFGB4495949956566667666D6699699D69D687888",
    "22332HIJKLMN522245449996966669C99959996DC9788878",
    "13B1HOPQIRSTU23144124C44C44444994C999DDC9DD7DD96",
    "3BB2HVWWXFYS3H3210130421224C144424CCC999DDDDD99D",
    "BBH3UVZTGabccd33BH0BB003012C40122C441C4CC9D9DDDC",
    "BHBBUVPGIXefSgdBBBBBBBH000001111014112004C9D999C",
    "UUAUUVMEhaebZi6NHHHBBBBBBB0BB13003100000CCCC4214",
    "AANUdgXfajEITcklBHHBUUUUHUHHHBHH00B00000000000HH",
    "NNNNNGEgmjFkZmiOdUNUUNNUUUHHUUUUHHHHB0HHBH00HHHH",
    "ddddNIebVIFaeMbRlNNNANNUNUUUUUUUUHHHHHUUHUUHHH00",
    "dddl1aeeEFFeIbQSmlAdBBddNA3BNUNNNUUNUUNUUUUUNddd",
    "lldnOhabbGFFeZWWopOVOV8OVVGOdNNdddNNddNNUUdn2OWq",
    "lllnOLjPMIEGWQQqMcpRFIIIVVGE5ldddddddddNdl3mooSo",
    "nnnnpSrXmfaapqWfmKIEFGVOVqXjaV5dlddddNlnOMSYMeee",
    "nnnnVhLaVQqIEsjKkegXmPGVWOXPhEEg3nldlndMcZmMbMZm",
    "nnntjLYcVQQWhrRmEGgTpErXTggPGEIEEgOllmcZWWPeePmm",
    "nnnnhLYfZFhEEIZEFaXWTaFVXIjRTEXMmPfPYmfQfPeajeYM",
    "nntlhicMhurjPFFsEFeQaGqTWIsXPXgZpfkZqqQPbbFhrjYk",
    "nnntIJYarhRkjsjMGbQWJWXggQjVqXTfkepvqQfYkFjRMckF",
    "ttttOMIsjJsEefmXfZqmXWZgXpMapGIXPePqvqQfKsjIYksG",
    "ttttpmKkjosRPqqPvgWfFpfbbWZKIaggPEFaqvpahjFKoijn",
    "ttt6PMbeeKRFJQETvjZQsfQmQFhfQeekEMEhEpQGRRkoFrat",
    "tttOZekMMojhoQsPQrWpkZWmbjffMFJesFXjjPXEMcaFiuVw",
    "wwwqTbeqQihhhahMIuReeZYZRQvKWPIXFRJFsIbFeEjhrrdt",
    "wwwnQTlvZKqvqIuKerrjIYSeIvXKqPemgEJjshEkEoruiGtn",
    "wwxlpqgsLIxqxxTheIjKTSoKfIsmQFKfZXFjjrrFYYcLoqwt",
    "wwwlqpMruGWPx8OvjTRRPioRFhsQZsfZcRaaFFuhYfYrEwtt",
    "xxxtvqmouXYMxxlxFaIaRsoEeikQobMJsFaFsFhsZZKu3xtt",
    "xxxxnqpbLjYcvpfxFhbIkLFIbJosrrhhrrFIshhsWZJVwtwt",
    "wxxxxQppbLFYYYQxjhbZKiksuhIGVWErurJbFrLKWZpxnwwt",
    "xwwnqfQvWbhhJFfvMikbioJuuvxxOGxvjuomFrLJkevtwwww",
    "tttnQfqvqMoJruopmokirsLuWvftwVfvPLYesrLsSsOwwwww",
    "wxwvttxqpQZcSJIZcSLruiSPlpSvxfSbuubWkhLLKigttwww",
    "xxxlvxxqWTMSiKYWZiLrrSQqoZYYZSYruruIqKLsikAwtwww",
    "lllVpwpqqPeKiLYpYcSLiYQfLuskckhuhikITZiiiglltwww",
    "tt6GfvvppmeSeiYqfcSiSQZZosssjjjMeMPJIZYKkmOAtnwt",
    "xt5XIWlQPjjIZLLxQcSiZQicSLSckPQQfZIJPPkeTGgVP3tt",
    "5OgFFmvqmFJaeFuGvSYQvSrLLsiYeXmVWbhrWKokZVVPGTOq",
    "nnlgRImOgXMaahuuvvvGrurciLhJPePfJrravWIPMIXPVgIG",
    "nnlWGGGTVIIEFjruGxFuuujIekeRZWZqpohcMZkegTTgXXGV",
    "tnlOgZmfpWXIGXajEIuuuriJsLFmpqWpvirsKbReTvvWaXWG",
    "ndd3WTPmWWWGGVggAOFhrursJLrRIbKcqbJmfRhkGqvTIFkR",
    "nnwlgmQQgWpTEXIGTpVahhrhosFXeckSWqWZorsoRWlpfmMb",
    "nwtnQmQfWWWpPFjjFEGgGaaRjjaReMgfkSiLLoKJRW5vvvTE",
]

PALETTE_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"


def checked_map(name, rows, width=48, height=48):
    if len(rows) != height or any(len(row) != width for row in rows):
        raise SystemExit(f"{name} must be {width}x{height}")
    for row in rows:
        for char in row:
            if char not in PALETTE_CHARS[:len(CAT_PALETTE)]:
                raise SystemExit(f"{name}: unknown palette char {char!r}")
    return rows


def png_chunk(kind, data):
    crc = zlib.crc32(kind + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", crc)


def build_png(rows):
    by_char = dict(zip(PALETTE_CHARS, CAT_PALETTE))
    height = len(rows)
    width = len(rows[0])
    raw = bytearray()
    for row in rows:
        raw.append(0)  # filter: None
        for char in row:
            raw.extend(by_char[char])
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + png_chunk(b"IHDR", ihdr)
        + png_chunk(b"IDAT", zlib.compress(bytes(raw), 9))
        + png_chunk(b"IEND", b"")
    )


def c_string(text):
    return '"' + text.replace("\\", "\\\\").replace('"', '\\"') + '"'


def main():
    checked_map("CAT_MAP", CAT_MAP)
    png = build_png(CAT_MAP)

    palette_chars = "".join(PALETTE_CHARS[:len(CAT_PALETTE)])
    palette_values = [
        (r << 24) | (g << 16) | (b << 8) | a for (r, g, b, a) in CAT_PALETTE
    ]

    lines = [
        "/* Generated by scripts/gen_cat_images.py. Do not edit by hand.",
        " * Cat photo: Wojciech Kumpicki / Pexels photo 2071882,",
        " * https://www.pexels.com/photo/2071882/",
        " * Cropped (250,250)-(1750,1750), resized to 48x48 and quantized to 60",
        " * colors; embedded PNG and direct RGBA use the same pixels.",
        " * License: Pexels License (https://www.pexels.com/license/).",
        " */",
        "#ifndef PROTOCOL_SHOWCASE_CAT_IMAGES_H",
        "#define PROTOCOL_SHOWCASE_CAT_IMAGES_H",
        "",
        f"#define CAT_PNG_WIDTH {len(CAT_MAP[0])}",
        f"#define CAT_PNG_HEIGHT {len(CAT_MAP)}",
        f"static const unsigned char CAT_PNG_BYTES[{len(png)}] = {{",
    ]
    for offset in range(0, len(png), 12):
        chunk = ", ".join(f"0x{b:02x}" for b in png[offset:offset + 12])
        comma = "," if offset + 12 < len(png) else ""
        lines.append(f"    {chunk}{comma}")
    lines += [
        "};",
        "",
        f"#define CAT_DIRECT_WIDTH {len(CAT_MAP[0])}",
        f"#define CAT_DIRECT_HEIGHT {len(CAT_MAP)}",
        "static const char *const CAT_DIRECT_MAP[CAT_DIRECT_HEIGHT] = {",
    ]
    for row in CAT_MAP:
        lines.append(f"    {c_string(row)},")
    lines += [
        "};",
        f'static const char CAT_DIRECT_PALETTE_CHARS[] = "{palette_chars}";',
        "static const uint32_t CAT_DIRECT_PALETTE_RGBA[] = {",
        "    " + ", ".join(f"0x{value:08x}u" for value in palette_values),
        "};",
        "",
        "#endif",
    ]
    out = Path(__file__).resolve().parent.parent / "src" / "cat_images.h"
    out.write_text("\n".join(lines) + "\n")
    print(f"wrote {out} ({len(png)} PNG bytes, {len(CAT_MAP[0])}x{len(CAT_MAP)} direct RGBA)")


if __name__ == "__main__":
    main()
