"""Render VRTime profile links offline. qr_encoder is Project Nayuki's qrcodegen 1.8.0 (MIT)."""
from __future__ import annotations

import base64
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


def _square_png(width: int, color_type: int, rows: list[bytes]) -> bytes:
    header = struct.pack(">IIBBBBB", width, width, 8, color_type, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", header) +
            _chunk(b"IDAT", zlib.compress(b"".join(rows))) + _chunk(b"IEND", b""))


def avatar_png(pixels: str) -> bytes:
    """Accept only a fixed-size RGBA raster, never an uploaded image file or its metadata."""
    width = 160
    stride = width * 4
    size = width * stride
    if not isinstance(pixels, str) or len(pixels) != 4 * ((size + 2) // 3):
        raise ValueError("头像需要 160×160 的 RGBA 像素")
    try:
        raw = base64.b64decode(pixels, validate=True)
    except ValueError as exc:
        raise ValueError("头像数据格式无效") from exc
    if len(raw) != size or base64.b64encode(raw).decode("ascii") != pixels:
        raise ValueError("头像数据格式无效")
    rows = [b"\x00" + raw[i:i + stride] for i in range(0, size, stride)]
    return _square_png(width, 6, rows)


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
    return _square_png(width, 0, rows)
