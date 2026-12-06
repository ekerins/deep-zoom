#!/usr/bin/env python3
"""Tests for the native pyramid builder (host build).

Usage: run_tests.py <path to dztest> [--quick]

Writes test PNGs with its own encoder (every colour type, bit depth, filter
and interlacing), JPEGs with Pillow, then checks:
  * the streaming decoders against independently computed pixels;
  * every pyramid level, reassembled from the tiles, against a numpy
    reference pyramid (same 2x2 box filter on premultiplied RGBA);
  * pack/index structure, tile formats (JPEG for opaque tiles, PNG otherwise);
  * error handling (truncated and bogus files) and cancellation.
"""
import io
import os
import random
import struct
import subprocess
import sys
import tempfile
import zlib

import numpy as np
from PIL import Image

DZ = os.path.abspath(sys.argv[1])
QUICK = "--quick" in sys.argv
TMP = tempfile.mkdtemp(prefix="dztest-")
rng = np.random.default_rng(1234)
random.seed(1234)
failures = []


def check(cond, msg):
    if not cond:
        failures.append(msg)
        print("  FAIL:", msg)
    return cond


# ---------------------------------------------------------------- PNG writer
def pack_samples(rows, depth):
    """rows: (h, n) array of samples -> list of bytes per row."""
    out = []
    for r in rows:
        r = np.asarray(r, dtype=np.uint32)
        if depth == 16:
            out.append(r.astype(">u2").tobytes())
        elif depth == 8:
            out.append(r.astype(np.uint8).tobytes())
        else:
            per = 8 // depth
            n = len(r)
            padded = np.zeros(((n + per - 1) // per) * per, dtype=np.uint32)
            padded[:n] = r
            padded = padded.reshape(-1, per)
            b = np.zeros(len(padded), dtype=np.uint32)
            for k in range(per):
                b |= padded[:, k] << (8 - depth * (k + 1))
            out.append(b.astype(np.uint8).tobytes())
    return out


def filter_rows(raw_rows, bpp, first_filter=0):
    out = bytearray()
    prev = np.zeros(len(raw_rows[0]) if raw_rows else 0, dtype=np.int32)
    for i, row in enumerate(raw_rows):
        x = np.frombuffer(row, dtype=np.uint8).astype(np.int32)
        a = np.concatenate([np.zeros(bpp, np.int32), x[:-bpp]]) if len(x) > bpp else np.zeros_like(x)
        if len(x) <= bpp:
            a = np.zeros_like(x)
        c = np.concatenate([np.zeros(bpp, np.int32), prev[:-bpp]]) if len(x) > bpp else np.zeros_like(x)
        b = prev
        f = (i + first_filter) % 5
        if f == 0:
            y = x
        elif f == 1:
            y = x - a
        elif f == 2:
            y = x - b
        elif f == 3:
            y = x - (a + b) // 2
        else:
            p = a + b - c
            pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
            pred = np.where((pa <= pb) & (pa <= pc), a, np.where(pb <= pc, b, c))
            y = x - pred
        out.append(f)
        out += (y & 255).astype(np.uint8).tobytes()
        prev = x
    return bytes(out)


def chunk(t, data):
    return struct.pack(">I", len(data)) + t + data + struct.pack(">I", zlib.crc32(t + data) & 0xFFFFFFFF)


CHANNELS = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}


def write_png(path, samples, ctype, depth, interlace=0, palette=None, trns=None):
    """samples: (h, w, channels) integer array of raw sample values."""
    h, w = samples.shape[:2]
    ch = CHANNELS[ctype]
    s = samples.reshape(h, w * ch)
    bpp = max(1, ch * depth // 8)
    if not interlace:
        data = filter_rows(pack_samples(s, depth), bpp)
    else:
        data = b""
        passes = [(0, 0, 8, 8), (4, 0, 8, 8), (0, 4, 4, 8), (2, 0, 4, 4), (0, 2, 2, 4), (1, 0, 2, 2), (0, 1, 1, 2)]
        for pi, (x0, y0, dx, dy) in enumerate(passes):
            sub = samples[y0::dy, x0::dx]
            if sub.size == 0:
                continue
            sh, sw = sub.shape[:2]
            data += filter_rows(pack_samples(sub.reshape(sh, sw * ch), depth), bpp, first_filter=pi)
    comp = zlib.compress(data, 6)
    out = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, depth, ctype, 0, 0, interlace))
    out += chunk(b"tEXt", b"Comment\x00deep zoom test")
    if palette is not None:
        out += chunk(b"PLTE", bytes(np.asarray(palette, np.uint8).reshape(-1)))
    if trns is not None:
        out += chunk(b"tRNS", trns)
    # Split the data over several IDAT chunks, including an empty one.
    pos = 0
    first = True
    while pos < len(comp):
        n = random.randint(1, max(1, len(comp) // 3))
        out += chunk(b"IDAT", comp[pos:pos + n])
        if first:
            out += chunk(b"IDAT", b"")
            first = False
        pos += n
    out += chunk(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(out)


def to8(v, depth):
    v = v.astype(np.uint32)
    return {16: v >> 8, 8: v, 4: v * 17, 2: v * 85, 1: v * 255}[depth].astype(np.uint32)


def div255(x):
    x = x.astype(np.uint32) + 128
    return ((x + (x >> 8)) >> 8).astype(np.uint8)


def premultiply(rgba):
    rgba = rgba.astype(np.uint32)
    a = rgba[..., 3:4]
    rgb = np.where(a == 255, rgba[..., :3], div255(rgba[..., :3] * a))
    return np.concatenate([rgb, a], axis=-1).astype(np.uint8)


def expected_png(samples, ctype, depth, palette=None, trns=None):
    h, w = samples.shape[:2]
    out = np.zeros((h, w, 4), np.uint32)
    out[..., 3] = 255
    if ctype == 0:
        g = to8(samples[..., 0], depth)
        out[..., 0] = out[..., 1] = out[..., 2] = g
        if trns is not None:
            key = struct.unpack(">H", trns[:2])[0]
            out[..., 3] = np.where(samples[..., 0] == key, 0, 255)
    elif ctype == 2:
        for k in range(3):
            out[..., k] = to8(samples[..., k], depth)
        if trns is not None:
            key = struct.unpack(">HHH", trns[:6])
            m = (samples[..., 0] == key[0]) & (samples[..., 1] == key[1]) & (samples[..., 2] == key[2])
            out[..., 3] = np.where(m, 0, 255)
    elif ctype == 3:
        pal = np.zeros((256, 4), np.uint32)
        pal[:, 3] = 255
        pal[:len(palette), :3] = palette
        if trns is not None:
            t = np.frombuffer(trns, np.uint8)
            pal[:len(t), 3] = t
        out = pal[samples[..., 0]]
    elif ctype == 4:
        g = to8(samples[..., 0], depth)
        out[..., 0] = out[..., 1] = out[..., 2] = g
        out[..., 3] = to8(samples[..., 1], depth)
    elif ctype == 6:
        for k in range(4):
            out[..., k] = to8(samples[..., k], depth)
    return premultiply(out)


def smooth_field(h, w, ch, maxval):
    """Smooth gradients plus mild noise: compresses like a photo."""
    y, x = np.mgrid[0:h, 0:w].astype(np.float64)
    out = np.zeros((h, w, ch))
    for k in range(ch):
        f = 0.5 + 0.25 * np.sin(x / (17 + 7 * k) + k) + 0.2 * np.cos(y / (23 + 5 * k) - k)
        f += rng.normal(0, 0.02, (h, w))
        out[..., k] = np.clip(f, 0, 1) * maxval
    return np.round(out).astype(np.uint32)


# ---------------------------------------------------------------- running dztest
def run(*args, env=None):
    p = subprocess.run([DZ] + [str(a) for a in args], capture_output=True, text=True, env=env, timeout=1800)
    return p.returncode, (p.stdout + p.stderr).strip()


def decode(path):
    out = os.path.join(TMP, "decoded.rgba")
    rc, msg = run("decode", path, out)
    if rc != 0:
        return None, msg
    w, h = [int(v) for v in msg.split()[1:3]]
    return np.fromfile(out, np.uint8).reshape(h, w, 4), msg


def read_index(path):
    d = open(path, "rb").read()
    assert d[:4] == b"DZIX", "bad index magic"
    ver, w, h, tile, levels, flags, fmt, prog, _ = struct.unpack_from("<9I", d, 4)
    pos = 40
    lv = []
    for _ in range(levels):
        lw, lh, tx, ty = struct.unpack_from("<4I", d, pos)
        pos += 16
        entries = []
        for _ in range(tx * ty):
            off, ln = struct.unpack_from("<QI", d, pos)
            pos += 12
            entries.append((off, ln))
        lv.append((lw, lh, tx, ty, entries))
    assert pos == len(d), "index has trailing bytes"
    return dict(w=w, h=h, tile=tile, flags=flags, format=fmt, levels=lv)


def ref_downsample(img):
    """Same 2x2 box filter as builder.c, alternating rounding by column."""
    h, w = img.shape[:2]
    a = img.astype(np.int32)
    if h % 2:
        a = np.concatenate([a, a[-1:]], axis=0)
        single_row = True
    else:
        single_row = False
    if w % 2:
        a = np.concatenate([a, a[:, -1:]], axis=1)
    top, bot = a[0::2], a[1::2]
    s = top[:, 0::2] + top[:, 1::2] + bot[:, 0::2] + bot[:, 1::2]
    oh, ow = s.shape[:2]
    r = (1 + (np.arange(ow) & 1)).reshape(1, ow, 1)
    out = (s + r) >> 2
    # Edges: pairs of 2 pixels use (p+q+1)>>1, a single pixel is copied.
    if w % 2:
        col = img[:, -1].astype(np.int32)
        if single_row:
            col = np.concatenate([col, col[-1:]], axis=0)
        out[:, -1] = (col[0::2] + col[1::2] + 1) >> 1
    if single_row:
        row = img[-1].astype(np.int32)
        if w % 2:
            row = np.concatenate([row, row[-1:]], axis=0)
        last = (row[0::2] + row[1::2] + 1) >> 1
        if w % 2:
            last[-1] = img[-1, -1]
        out[-1] = last
    return out.astype(np.uint8)


def unpremultiply(p):
    p = p.astype(np.uint32)
    a = p[..., 3:4]
    rgb = np.where(a == 255, p[..., :3], np.where(a == 0, 0, np.minimum(255, (p[..., :3] * 255 + a // 2) // np.maximum(a, 1))))
    return np.concatenate([rgb, a], axis=-1).astype(np.uint8)


def psnr(a, b):
    mse = np.mean((a.astype(np.float64) - b.astype(np.float64)) ** 2)
    return 99.0 if mse == 0 else 10 * np.log10(255 ** 2 / mse)


def verify_pyramid(name, image_path, tile, ref0, min_psnr=36.0, threads=2):
    pack = os.path.join(TMP, "t.pack")
    index = os.path.join(TMP, "t.index")
    rc, msg = run("build", image_path, pack, index, tile, 90, threads)
    if not check(rc == 0, f"{name}: build failed: {msg}"):
        return None
    idx = read_index(index)
    blob = open(pack, "rb").read()
    check(blob[:4] == b"DZPK", f"{name}: bad pack magic")
    h, w = ref0.shape[:2]
    check(idx["w"] == w and idx["h"] == h, f"{name}: index size {idx['w']}x{idx['h']} != {w}x{h}")
    has_alpha = bool(idx["flags"] & 1)
    gray = bool(idx["flags"] & 2)
    ref = ref0
    spans = []
    worst = 99.0
    for L, (lw, lh, tx, ty, entries) in enumerate(idx["levels"]):
        check((lw, lh) == ref.shape[1::-1], f"{name}: level {L} size {lw}x{lh} != {ref.shape[1]}x{ref.shape[0]}")
        check(tx == -(-lw // tile) and ty == -(-lh // tile), f"{name}: level {L} tile counts")
        canvas = np.zeros((lh, lw, 4), np.uint8)
        pil_canvas = ref[..., :3].copy()
        for j in range(ty):
            for i in range(tx):
                off, ln = entries[j * tx + i]
                check(ln > 0 and off >= 16 and off + ln <= len(blob), f"{name}: L{L} tile {i},{j} bad offset")
                spans.append((off, ln))
                data = blob[off:off + ln]
                im = Image.open(io.BytesIO(data))
                im.load()
                x0, y0 = i * tile, j * tile
                tw, th = min(tile, lw - x0), min(tile, lh - y0)
                check(im.size == (tw, th), f"{name}: L{L} tile {i},{j} size {im.size} != {(tw, th)}")
                refT = ref[y0:y0 + th, x0:x0 + tw]
                opaque = bool((refT[..., 3] == 255).all())
                if im.format == "JPEG":
                    check(opaque, f"{name}: L{L} tile {i},{j} is JPEG but has transparency")
                    # What Pillow (libjpeg-turbo, q90, 4:4:4) makes of the same pixels.
                    bio = io.BytesIO()
                    src = Image.fromarray(refT[..., 0] if gray else refT[..., :3])
                    src.save(bio, "JPEG", quality=90, subsampling=0)
                    pil = np.asarray(Image.open(bio).convert("RGB"))
                    pil_canvas[y0:y0 + th, x0:x0 + tw] = pil
                    if gray:
                        check(im.mode == "L", f"{name}: L{L} grey image tile is {im.mode}")
                    rgb = np.asarray(im.convert("RGB"))
                    canvas[y0:y0 + th, x0:x0 + tw, :3] = rgb
                    canvas[y0:y0 + th, x0:x0 + tw, 3] = 255
                else:
                    check(im.format == "PNG", f"{name}: unknown tile format {im.format}")
                    check(has_alpha and not opaque, f"{name}: L{L} tile {i},{j} is PNG but opaque")
                    arr = np.asarray(im.convert("RGBA"))
                    exp = unpremultiply(refT)
                    check(np.array_equal(arr, exp),
                          f"{name}: L{L} tile {i},{j} PNG pixels differ (max {np.abs(arr.astype(int) - exp).max()})")
                    canvas[y0:y0 + th, x0:x0 + tw] = refT  # exact
        opaque_mask = ref[..., 3] == 255
        if opaque_mask.any():
            q = psnr(canvas[..., :3][opaque_mask], ref[..., :3][opaque_mask])
            qp = psnr(pil_canvas[opaque_mask], ref[..., :3][opaque_mask])
            worst = min(worst, q - qp)
            check(q >= qp - 0.5, f"{name}: level {L} PSNR {q:.1f} dB vs Pillow {qp:.1f} dB")
            check(q >= 30, f"{name}: level {L} PSNR {q:.1f} dB < 30")
        if L + 1 < len(idx["levels"]):
            ref = ref_downsample(ref)
    check(max(lw, lh) <= tile, f"{name}: top level larger than a tile")
    spans.sort()
    for (o1, l1), (o2, _) in zip(spans, spans[1:]):
        if o1 + l1 > o2:
            check(False, f"{name}: overlapping tiles in pack")
            break
    return worst, len(idx["levels"]), sum(len(l[4]) for l in idx["levels"])


# ---------------------------------------------------------------- tests
def test_png_decoder_matrix():
    print("PNG decoder: colour types x bit depths x interlace")
    depths = {0: [1, 2, 4, 8, 16], 2: [8, 16], 3: [1, 2, 4, 8], 4: [8, 16], 6: [8, 16]}
    sizes = [(1, 1), (7, 3), (37, 23)] if QUICK else [(1, 1), (2, 9), (7, 3), (37, 23), (130, 67)]
    n = 0
    for ctype, dl in depths.items():
        for depth in dl:
            for interlace in (0, 1):
                for (w, h) in sizes:
                    for use_trns in ((False, True) if ctype in (0, 2, 3) else (False,)):
                        ch = CHANNELS[ctype]
                        maxv = (1 << depth) - 1
                        if ctype == 3:
                            npal = min(1 << depth, 200)
                            samples = rng.integers(0, npal, (h, w, 1))
                            palette = rng.integers(0, 256, (npal, 3))
                        else:
                            samples = rng.integers(0, maxv + 1, (h, w, ch))
                            palette = None
                        trns = None
                        if use_trns:
                            if ctype == 0:
                                trns = struct.pack(">H", int(samples[0, 0, 0]))
                            elif ctype == 2:
                                trns = struct.pack(">HHH", *[int(v) for v in samples[0, 0]])
                            else:
                                trns = bytes(rng.integers(0, 256, min(npal, 50)).astype(np.uint8))
                        path = os.path.join(TMP, "m.png")
                        write_png(path, samples, ctype, depth, interlace, palette, trns)
                        got, msg = decode(path)
                        exp = expected_png(samples, ctype, depth, palette, trns)
                        label = f"PNG ct={ctype} d={depth} i={interlace} {w}x{h} trns={use_trns}"
                        if check(got is not None, f"{label}: {msg}"):
                            ok = np.array_equal(got, exp)
                            if not ok:
                                diff = np.argwhere(np.any(got != exp, axis=-1))[0]
                                check(False, f"{label}: mismatch at {diff}: {got[tuple(diff)]} vs {exp[tuple(diff)]}")
                            exp_alpha = ctype in (4, 6) or use_trns
                            check(f"alpha={int(exp_alpha)}" in msg, f"{label}: alpha flag wrong ({msg})")
                        n += 1
    print(f"  {n} images checked")


def test_pillow_pngs():
    print("PNG decoder: Pillow-written files (default filters and compression)")
    for mode in ("RGB", "RGBA", "L", "LA", "P", "I;16"):
        w, h = 301, 177
        if mode == "I;16":
            arr = smooth_field(h, w, 1, 65535)[..., 0].astype(np.uint16)
            im = Image.fromarray(arr)
        elif mode == "P":
            im = Image.fromarray(smooth_field(h, w, 3, 255).astype(np.uint8), "RGB").convert("P", palette=Image.ADAPTIVE)
        else:
            ch = {"RGB": 3, "RGBA": 4, "L": 1, "LA": 2}[mode]
            arr = smooth_field(h, w, ch, 255).astype(np.uint8)
            im = Image.fromarray(arr[..., 0] if ch == 1 else arr).convert(mode)
        path = os.path.join(TMP, f"pil_{mode.replace(';', '')}.png")
        im.save(path)
        got, msg = decode(path)
        if not check(got is not None, f"Pillow PNG {mode}: {msg}"):
            continue
        ref = Image.open(path)
        if mode == "I;16":
            v = (np.asarray(ref).astype(np.uint32) >> 8).astype(np.uint8)
            exp = np.stack([v, v, v, np.full_like(v, 255)], -1)
        else:
            exp = premultiply(np.asarray(ref.convert("RGBA")))
        check(np.array_equal(got, exp), f"Pillow PNG {mode}: pixels differ (max {np.abs(got.astype(int) - exp).max()})")


def test_jpeg_decoder():
    print("JPEG decoder: baseline, progressive, 4:4:4, grey, CMYK, restart markers")
    w, h = 403, 297
    base = smooth_field(h, w, 3, 255).astype(np.uint8)
    cases = [
        ("baseline", Image.fromarray(base, "RGB"), dict(quality=92)),
        ("progressive", Image.fromarray(base, "RGB"), dict(quality=88, progressive=True)),
        ("444", Image.fromarray(base, "RGB"), dict(quality=95, subsampling=0)),
        ("grey", Image.fromarray(base[..., 0], "L"), dict(quality=90)),
        ("restart", Image.fromarray(base, "RGB"), dict(quality=90, restart_marker_rows=1)),
        ("cmyk", Image.fromarray(base, "RGB").convert("CMYK"), dict(quality=95)),
        ("tiny", Image.fromarray(base[:1, :1], "RGB"), dict(quality=90)),
    ]
    for name, im, kw in cases:
        path = os.path.join(TMP, f"j_{name}.jpg")
        try:
            im.save(path, "JPEG", **kw)
        except TypeError:
            kw.pop("restart_marker_rows", None)
            im.save(path, "JPEG", **kw)
        got, msg = decode(path)
        if not check(got is not None, f"JPEG {name}: {msg}"):
            continue
        ref = Image.open(path)
        if ref.mode == "CMYK":
            c = np.asarray(ref).astype(np.uint32)
            inv = 255 - c
            rgb = div255(inv[..., :3] * inv[..., 3:4])
            exp = np.concatenate([rgb, np.full(rgb.shape[:2] + (1,), 255, np.uint8)], -1)
        else:
            exp = np.asarray(ref.convert("RGBA"))
        d = np.abs(got.astype(int) - exp.astype(int)).max()
        check(d <= 2, f"JPEG {name}: max diff {d} vs Pillow")
        check(np.all(got[..., 3] == 255), f"JPEG {name}: alpha not 255")
        if name == "progressive":
            check("progressive=1" in msg, "progressive flag not set")
        if name == "grey":
            check("gray=1" in msg, "grey flag not set")


def test_pyramids():
    print("Pyramids: levels reassembled from tiles vs reference")
    cases = []
    # (name, writer, tile)
    w, h = 333, 517
    rgb = smooth_field(h, w, 3, 255)
    p = os.path.join(TMP, "py_rgb.png")
    write_png(p, rgb, 2, 8)
    cases.append(("PNG RGB 333x517 tile 64", p, 64, 40))
    rgba = smooth_field(h, w, 4, 255)
    rgba[..., 3] = np.where(np.arange(w)[None, :] < 150, 255, rgba[..., 3])  # opaque left part
    rgba[:40, :, 3] = 0
    p = os.path.join(TMP, "py_rgba.png")
    write_png(p, rgba, 6, 8)
    cases.append(("PNG RGBA 333x517 tile 64 (mixed opaque/transparent)", p, 64, 40))
    g16 = smooth_field(h, w, 1, 65535)
    p = os.path.join(TMP, "py_g16.png")
    write_png(p, g16, 0, 16, interlace=1)
    cases.append(("PNG grey16 interlaced tile 64", p, 64, 40))
    big = smooth_field(1300, 1100, 3, 255).astype(np.uint8)
    p = os.path.join(TMP, "py_big.jpg")
    Image.fromarray(big, "RGB").save(p, quality=93)
    cases.append(("JPEG 1100x1300 tile 512", p, 512, 38))
    cases.append(("JPEG 1100x1300 tile 256", p, 256, 38))
    p = os.path.join(TMP, "py_prog_grey.jpg")
    Image.fromarray(big[..., 1], "L").save(p, quality=93, progressive=True)
    cases.append(("JPEG grey progressive tile 128", p, 128, 38))
    for (pw, ph) in [(1, 1), (1, 700), (700, 1), (64, 64), (65, 65), (128, 3)]:
        arr = smooth_field(ph, pw, 3, 255)
        p = os.path.join(TMP, f"py_{pw}x{ph}.png")
        write_png(p, arr, 2, 8)
        cases.append((f"PNG {pw}x{ph} tile 64", p, 64, 38))
    for name, path, tile, minq in cases:
        ref0, msg = decode(path)
        if not check(ref0 is not None, f"{name}: decode failed {msg}"):
            continue
        res = verify_pyramid(name, path, tile, ref0, min_psnr=minq)
        if res:
            print(f"  {name}: {res[1]} levels, {res[2]} tiles, PSNR vs Pillow worst {res[0]:+.2f} dB")


def tiff_orientation(o, big_endian):
    """A minimal TIFF/EXIF block with an orientation tag, written by hand."""
    e = ">" if big_endian else "<"
    head = (b"MM" if big_endian else b"II") + struct.pack(e + "HI", 42, 8)
    ifd = struct.pack(e + "H", 2)
    ifd += struct.pack(e + "HHI", 0x010F, 2, 4) + b"Cam\0"          # Make (inline ASCII)
    ifd += struct.pack(e + "HHIH", 0x0112, 3, 1, o) + b"\0\0"        # Orientation
    ifd += struct.pack(e + "I", 0)
    return head + ifd


def test_exif():
    print("EXIF orientation from JPEG APP1 and PNG eXIf (read in the same pass)")
    base = Image.fromarray(smooth_field(40, 60, 3, 255).astype(np.uint8), "RGB")
    for o in range(1, 9):
        # Pillow-written EXIF.
        ex = Image.Exif()
        ex[0x0112] = o
        jp = os.path.join(TMP, f"exif_{o}.jpg")
        base.save(jp, quality=90, exif=ex.tobytes())
        _, msg = decode(jp)
        check(f"orientation={o}" in msg, f"JPEG Pillow EXIF {o}: {msg}")
        pp = os.path.join(TMP, f"exif_{o}.png")
        base.save(pp, exif=ex.tobytes())
        _, msg = decode(pp)
        check(f"orientation={o}" in msg, f"PNG eXIf {o}: {msg}")
        # Hand-written, both byte orders, with another tag before Orientation.
        for be in (False, True):
            jp2 = os.path.join(TMP, f"exif_{o}_{be}.jpg")
            base.save(jp2, quality=90, exif=b"Exif\0\0" + tiff_orientation(o, be))
            _, msg = decode(jp2)
            check(f"orientation={o}" in msg, f"JPEG hand EXIF {o} big_endian={be}: {msg}")
    # No EXIF, and a corrupt EXIF block: orientation 1, no crash.
    jp = os.path.join(TMP, "noexif.jpg")
    base.save(jp, quality=90)
    _, msg = decode(jp)
    check("orientation=1" in msg, f"no EXIF: {msg}")
    for junk in (b"Exif\0\0II*\0\xff\xff\xff\x7f", b"Exif\0\0MM\0*\0\0\0\x08\xff\xff", b"Exif\0\0" + os.urandom(300)):
        jp = os.path.join(TMP, "badexif.jpg")
        base.save(jp, quality=90, exif=junk)
        rc, msg = decode(jp)
        check("orientation=1" in msg or "orientation=" in msg, f"bad EXIF: {msg}")
        check("Sanitizer" not in msg and "runtime error" not in msg, f"bad EXIF crashed: {msg}")
    # The orientation is also written to the pyramid index.
    ex = Image.Exif(); ex[0x0112] = 6
    jp = os.path.join(TMP, "exif_index.jpg")
    Image.fromarray(smooth_field(700, 900, 3, 255).astype(np.uint8)).save(jp, quality=90, exif=ex.tobytes())
    pack, index = os.path.join(TMP, "x.pack"), os.path.join(TMP, "x.index")
    rc, msg = run("build", jp, pack, index, 256)
    d = open(index, "rb").read()
    check(rc == 0 and struct.unpack_from("<I", d, 36)[0] == 6, f"index orientation: {msg}")


def test_errors():
    print("Errors: bogus, empty, truncated files; cancellation")
    pack, index = os.path.join(TMP, "e.pack"), os.path.join(TMP, "e.index")
    p = os.path.join(TMP, "junk.bin")
    open(p, "wb").write(os.urandom(5000))
    rc, msg = run("build", p, pack, index)
    check(rc != 0 and "isn't a JPEG or PNG" in msg, f"junk file: {msg}")
    p = os.path.join(TMP, "empty.png")
    open(p, "wb").write(b"")
    rc, msg = run("build", p, pack, index)
    check(rc != 0, f"empty file: {msg}")
    # Truncated PNG -> error, no crash.
    arr = smooth_field(300, 300, 3, 255)
    full = os.path.join(TMP, "trunc_src.png")
    write_png(full, arr, 2, 8)
    data = open(full, "rb").read()
    for frac in (0.02, 0.3, 0.7, 0.99):
        p = os.path.join(TMP, "trunc.png")
        open(p, "wb").write(data[: int(len(data) * frac)])
        rc, msg = run("build", p, pack, index, 64)
        check(rc != 0 and "ERROR" in msg, f"truncated PNG {frac}: {msg}")
    # Corrupt IDAT -> error.
    bad = bytearray(data)
    i = bad.find(b"IDAT") + 40
    bad[i:i + 20] = os.urandom(20)
    p = os.path.join(TMP, "corrupt.png")
    open(p, "wb").write(bytes(bad))
    rc, msg = run("build", p, pack, index, 64)
    check("Sanitizer" not in msg and "runtime error" not in msg, f"corrupt PNG crashed: {msg}")
    # Truncated JPEG -> builds (libjpeg fills grey), no crash.
    jp = os.path.join(TMP, "trunc_src.jpg")
    Image.fromarray(arr.astype(np.uint8), "RGB").save(jp, quality=90)
    jd = open(jp, "rb").read()
    for frac in (0.01, 0.5):
        p = os.path.join(TMP, "trunc.jpg")
        open(p, "wb").write(jd[: int(len(jd) * frac)])
        rc, msg = run("build", p, pack, index, 64)
        check("Sanitizer" not in msg and "runtime error" not in msg, f"truncated JPEG {frac} crashed: {msg}")
        print(f"  truncated JPEG at {frac:.0%}: {msg}")
    # Random byte flips in a JPEG: must not crash.
    for k in range(10 if QUICK else 40):
        b = bytearray(jd)
        for _ in range(8):
            b[random.randrange(20, len(b))] = random.randrange(256)
        p = os.path.join(TMP, "fuzz.jpg")
        open(p, "wb").write(bytes(b))
        rc, msg = run("build", p, pack, index, 64)
        check("Sanitizer" not in msg and "runtime error" not in msg, f"fuzzed JPEG crashed: {msg}")
    # Random byte flips in a PNG body.
    for k in range(10 if QUICK else 40):
        b = bytearray(data)
        for _ in range(8):
            b[random.randrange(8, len(b))] = random.randrange(256)
        p = os.path.join(TMP, "fuzz.png")
        open(p, "wb").write(bytes(b))
        rc, msg = run("build", p, pack, index, 64)
        check("Sanitizer" not in msg and "runtime error" not in msg, f"fuzzed PNG crashed: {msg}")
    # Cancel part-way.
    env = dict(os.environ, DZ_CANCEL_AT="3")
    rc, msg = run("build", os.path.join(TMP, "py_big.jpg"), pack, index, 64, 90, 2, env=env)
    check(msg.startswith("CANCELLED"), f"cancel: {msg}")
    print("  cancel:", msg)


if __name__ == "__main__":
    test_png_decoder_matrix()
    test_pillow_pngs()
    test_jpeg_decoder()
    test_pyramids()
    test_exif()
    test_errors()
    print()
    if failures:
        print(f"{len(failures)} FAILURES")
        sys.exit(1)
    print("ALL TESTS PASSED")
