"""Render VRTime profile links offline. qr_encoder is Project Nayuki's qrcodegen 1.8.0 (MIT)."""
from __future__ import annotations

import re
import struct
import zlib
from urllib.parse import urlsplit

if __package__:
    from .qr_encoder import QrCode
else:
    from qr_encoder import QrCode


def _chunk(kind: bytes, data: bytes) -> bytes:
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))


def normalize_origin(origin: str) -> str:
    """Accept only an HTTP(S) origin, never a userinfo, path, query, or fragment."""
    pattern = r"https?://(?:[A-Za-z0-9.\-]{1,253}|\[[A-Fa-f0-9:.]{2,45}\])(?::[0-9]{1,5})?/?"
    if not isinstance(origin, str) or not re.fullmatch(pattern, origin):
        raise ValueError("请使用服务器的 HTTP 或 HTTPS 根地址")
    parts = urlsplit(origin)  # Also validates bracketed IPv6 literals.
    host = parts.hostname or ""
    label = r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
    if parts.port == 0 or (":" not in host and not all(re.fullmatch(label, s) for s in host.split("."))):
        raise ValueError("服务器地址无效")
    return origin.removesuffix("/")


def qr_png(origin: str, token: str) -> bytes:
    """A square grayscale PNG with a four-module quiet zone and no metadata."""
    origin = normalize_origin(origin)
    if not re.fullmatch(r"[A-Za-z0-9_-]{32}", token):
        raise ValueError("个人页链接已失效")

    link = origin + "/p/" + token
    qr = QrCode.encode_text(link, QrCode.Ecc.QUARTILE)
    size, scale = qr.get_size(), 8
    width = (size + 8) * scale
    rows = []
    for y in range(-4, size + 4):
        pixels = b"".join((b"\x00" if qr.get_module(x, y) else b"\xff") * scale
                          for x in range(-4, size + 4))
        rows.append((b"\x00" + pixels) * scale)
    header = struct.pack(">IIBBBBB", width, width, 8, 0, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", header) +
            _chunk(b"IDAT", zlib.compress(b"".join(rows))) + _chunk(b"IEND", b""))
