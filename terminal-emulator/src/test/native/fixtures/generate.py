#!/usr/bin/env python3
"""Regenerate the self-contained Kitty graphics APC fixtures."""

import base64
import struct
import zlib
from pathlib import Path

OUT = Path(__file__).resolve().parent


def apc(control, payload=b""):
    body = control.encode() + (b";" + base64.b64encode(payload) if payload else b"")
    return b"\x1b_G" + body + b"\x1b\\"


def png_chunk(tag, data):
    return (
        struct.pack(">I", len(data))
        + tag
        + data
        + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    )


def png_with_dims(width, height):
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    idat = zlib.compress(b"\x00\xff\x00\x00\xff", 9)
    return b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", ihdr) + png_chunk(b"IDAT", idat) + png_chunk(b"IEND", b"")


def png_1x1():
    return png_with_dims(1, 1)


def chunked_png_apc(image_id, png):
    encoded = base64.b64encode(png)
    split = 32
    return (
        b"\x1b_Ga=T,f=100,i=" + str(image_id).encode() + b",m=1,q=2;"
        + encoded[:split]
        + b"\x1b\\"
        + b"\x1b_Gm=0,i=" + str(image_id).encode() + b",q=2;"
        + encoded[split:]
        + b"\x1b\\"
    )


rgb_2x2 = bytes([255, 0, 0, 0, 255, 0, 0, 0, 255, 255, 255, 255])

files = {
    "kitty_rgb_2x2.apc": apc(
        "a=T,f=24,i=1,s=2,v=2,c=2,r=1,p=7,z=5,q=2", rgb_2x2
    ),
    "kitty_rgb_2x2_zlib.apc": apc(
        "a=T,f=24,o=z,i=2,s=2,v=2,c=1,r=1,q=2", zlib.compress(rgb_2x2, 9)
    ),
    "kitty_png_1x1.apc": apc("a=T,f=100,i=9,q=1", png_1x1()),
    "kitty_png_1x1_zlib.apc": apc("a=T,f=100,o=z,i=10,q=2", zlib.compress(png_1x1(), 9)),
    "kitty_png_1x1_chunked.apc": chunked_png_apc(11, png_1x1()),
    "kitty_png_oversized_header.apc": apc("a=T,f=100,i=13,q=1", png_with_dims(4097, 1)),
    "kitty_png_zlib_bomb.apc": apc("a=T,f=100,o=z,i=14,q=1", zlib.compress(b"\x00" * (9 * 1024 * 1024), 9)),
    "kitty_rgba_1200x1200_zlib.apc": apc(
        "a=T,f=32,o=z,i=20,s=1200,v=1200,c=1,r=1,q=2",
        zlib.compress(b"\x00" * (1200 * 1200 * 4), 9),
    ),
    "kitty_rgba_1200x1200_zlib_2.apc": apc(
        "a=T,f=32,o=z,i=21,s=1200,v=1200,c=1,r=1,q=2",
        zlib.compress(b"\x00" * (1200 * 1200 * 4), 9),
    ),
}

for name, data in files.items():
    (OUT / name).write_bytes(data)
    print(f"{name}: {len(data)} bytes")
