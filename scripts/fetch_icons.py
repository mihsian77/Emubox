#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""给模拟器条目找「真正的应用图标」，替代作者头像。

三条路径，按质量排序：

1. `--probe`  仓库里现成的图标（F-Droid 的 fastlane icon / Android 的 mipmap），
              走 jsDelivr 按约定路径 HEAD，命中即停，单仓库 1~4 次请求。
              命中率约 22%（302 条里 ~60 条），但对开源安卓工程最准。
2. `--apk`    从 release APK 里提取 launcher 图标。APK 是 zip，
              只 Range 读尾部中央目录 + 图标本体，12MB 的包实际只拉 200KB 左右。
              混淆过的包（资源名 res/as.png 这种）按「体积 3~60KB + 正方形 + 96~512px」
              猜，实测 10/10 能抽到图，但约三成需要人工复核（可能抽到手柄贴图）。
3. `--sheet`  把抽到的图拼成对照表，人工过一遍，把错的写进 icons/overrides.json。

单条命令：
    python3 scripts/fetch_icons.py --probe
    python3 scripts/fetch_icons.py --apk --limit 20
    python3 scripts/fetch_icons.py --sheet
"""
import argparse, io, json, os, re, struct, sys, urllib.error, urllib.request, zlib
from concurrent.futures import ThreadPoolExecutor
from jsonio import save

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REGISTRY = os.path.join(ROOT, "data/emulator-registry.json")
ICON_DIR = os.path.join(ROOT, "icons")
RESULT = os.path.join(ROOT, "icons", "resolved.json")
STAGE_DIR = os.path.join(ICON_DIR, "_staging")
STAGE_LOG = os.path.join(STAGE_DIR, "results.json")
UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"}
# ghfast.top 2026-11 起对 release 资产返回空；换成实测可用的 gh-proxy
PROXY = "https://gh-proxy.com/"

# F-Droid / 常见 Android 工程约定，命中即停
CANDIDATE_PATHS = [
    "fastlane/metadata/android/en-US/images/icon.png",
    "fastlane/metadata/android/zh-CN/images/icon.png",
    "app/src/main/ic_launcher-playstore.png",
    "app/src/main/res/mipmap-xxxhdpi/ic_launcher.png",
    "app/src/main/res/mipmap-xxhdpi/ic_launcher.png",
    "app/src/main/res/mipmap-xhdpi/ic_launcher.png",
    "android/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png",
    "android/app/src/main/res/mipmap-xxhdpi/ic_launcher.png",
    "res/mipmap-xxxhdpi/ic_launcher.png",
]


def http(url, start=None, end=None, timeout=30, method=None):
    h = dict(UA)
    if start is not None:
        h["Range"] = f"bytes={start}-{end if end is not None else ''}"
    req = urllib.request.Request(url, headers=h, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read(), r.headers


def probe_repo(repo):
    for branch in ("main", "master"):
        for path in CANDIDATE_PATHS:
            url = f"https://cdn.jsdelivr.net/gh/{repo}@{branch}/{path}"
            try:
                _, hdrs = http(url, method="HEAD", timeout=12)
                size = int(hdrs.get("Content-Length") or 0)
                if size > 1500:
                    return url, path
            except Exception:
                continue
    return None, None


# ---------- APK：zip 中央目录 + 图标条目 ----------

def _apk_tail(url, n=131072):
    _, hdrs = http(url, method="HEAD")
    total = int(hdrs.get("Content-Length") or 0)
    if not total:
        raise ValueError("no content-length")
    body, _ = http(url, max(0, total - n), total - 1)
    return body, total


def _apk_entries(url):
    tail, total = _apk_tail(url)
    i = tail.rfind(b"PK\x05\x06")
    if i < 0:
        raise ValueError("EOCD not found")
    *_, cd_size, cd_off, _clen = struct.unpack("<IHHHHIIH", tail[i:i + 22])
    if cd_off + cd_size <= total:
        cd, _ = http(url, cd_off, cd_off + cd_size - 1)
    else:
        start = len(tail) - (total - cd_off)
        cd = tail[start:start + cd_size]
    out, p = [], 0
    while p + 46 <= len(cd) and cd[p:p + 4] == b"PK\x01\x02":
        (_sig, _vm, _vn, _fl, method, _tm, _dt, _crc, csize, usize,
         nlen, elen, clen, _dsk, _ia, _ea, lho) = struct.unpack("<IHHHHHHIIIHHHHHII", cd[p:p + 46])
        out.append(dict(name=cd[p + 46:p + 46 + nlen].decode("utf-8", "replace"),
                        method=method, csize=csize, usize=usize, lho=lho))
        p += 46 + nlen + elen + clen
    return out


def _entry_bytes(url, ent):
    hdr, _ = http(url, ent["lho"], ent["lho"] + 29)
    nlen, elen = struct.unpack("<HH", hdr[26:30])
    start = ent["lho"] + 30 + nlen + elen
    raw, _ = http(url, start, start + ent["csize"] - 1)
    if ent["method"] == 0:
        return raw
    if ent["method"] == 8:
        return zlib.decompress(raw, -15)
    raise ValueError("unsupported compression")


def _png_size(blob):
    if blob[:8] != b"\x89PNG\r\n\x1a\n" or blob[12:16] != b"IHDR":
        return None
    return struct.unpack(">II", blob[16:24])


def _image_size(head):
    """从条目头部读 PNG / WebP 尺寸（无 PIL 依赖，供快速筛选）。"""
    size = _png_size(head)
    if size:
        return size
    if len(head) >= 30 and head[:4] == b"RIFF" and head[8:12] == b"WEBP":
        chunk = head[12:16]
        try:
            if chunk == b"VP8X" and len(head) >= 30:
                w = 1 + int.from_bytes(head[24:27], "little")
                h = 1 + int.from_bytes(head[27:30], "little")
                return w, h
            if chunk == b"VP8 " and len(head) >= 30 and head[23:26] == b"\x9d\x01\x2a":
                w = int.from_bytes(head[26:28], "little") & 0x3fff
                h = int.from_bytes(head[28:30], "little") & 0x3fff
                return w, h
            if chunk == b"VP8L" and len(head) >= 25 and head[20] == 0x2f:
                b = int.from_bytes(head[21:25], "little")
                return (b & 0x3fff) + 1, ((b >> 14) & 0x3fff) + 1
        except Exception:
            return None
    return None


def pick_launcher(url, entries):
    """先按标准名取（含 ic_launcher_round.webp 等变体）；混淆包按几何特征猜。"""
    named = [e for e in entries
             if re.search(r"(?:^|/)(ic_launcher|app_?icon|ic_?app|launcher|applogo)[^/]*\.(png|webp)$",
                          e["name"], re.I)]
    if named:
        clean = [e for e in named
                 if not re.search(r"foreground|background|monochrome|adaptive|round", e["name"], re.I)]
        pool = clean or named
        pool.sort(key=lambda e: -e["usize"])
        return pool[0]
    pool = [e for e in entries
            if e["name"].lower().endswith((".png", ".webp")) and 2500 <= e["usize"] <= 120000]
    pool.sort(key=lambda e: -e["usize"])
    scored = []
    for ent in pool[:24]:
        try:
            head = _entry_bytes_head(url, ent)
        except Exception:
            continue
        size = _image_size(head)
        if not size:
            continue
        w, h = size
        if w == h and 96 <= w <= 512:
            scored.append((w, ent))
    if not scored:
        return None
    scored.sort(key=lambda x: -x[0])
    return scored[0][1]


def _entry_bytes_head(url, ent, n=33):
    hdr, _ = http(url, ent["lho"], ent["lho"] + 29)
    nlen, elen = struct.unpack("<HH", hdr[26:30])
    start = ent["lho"] + 30 + nlen + elen
    blob, _ = http(url, start, start + n - 1)
    return blob


# ---------- 三种模式 ----------

def load_registry():
    return json.load(open(REGISTRY, encoding="utf-8"))["emulators"]


def cmd_probe(limit, ids=None):
    # --ids 之前没接进 probe 分支，带 --ids 也会把全库重跑一遍并覆盖已有图标
    ems = [e for e in load_registry() if e.get("repo") and "/" in e["repo"]]
    if ids:
        ems = [e for e in ems if e["id"] in ids]
    ems = ems[:limit or None]
    hits = {}

    os.makedirs(ICON_DIR, exist_ok=True)

    def work(e):
        """命中就顺手落盘：自托管比每次回源 jsDelivr 稳，也方便人工复核。
        已经是同尺寸正方的 PNG 才收，避免把圆形 mask 或横幅当图标。"""
        try:
            url, path = probe_repo(e["repo"])
            if not url:
                return e["id"], "miss"
            blob, _ = http(url)
            size = _png_size(blob) if blob[:4] == b"\x89PNG" else None
            if not size:
                return e["id"], "not-png"
            w, h = size
            if w != h or w < 72:
                return e["id"], f"bad-shape {w}x{h}"
            open(os.path.join(ICON_DIR, e["id"] + ".png"), "wb").write(blob)
            return e["id"], path
        except Exception as ex:
            return e["id"], "err " + str(ex)[:40]

    with ThreadPoolExecutor(16) as pool:
        for i, (eid, st) in enumerate(pool.map(work, ems), 1):
            if not st.startswith(("miss", "not-png", "bad-shape", "err")):
                hits[eid] = {"url": f"icons/{eid}.png", "path": st, "via": "repo"}
            if i % 50 == 0:
                print(f"{i}/{len(ems)} 命中 {len(hits)}", flush=True)
    merge(hits)
    print(f"repo 命中 {len(hits)}")


def cmd_apk(limit, ids):
    os.makedirs(ICON_DIR, exist_ok=True)
    ems = load_registry()
    if ids:
        ems = [e for e in ems if e["id"] in ids]
    else:
        ems = [e for e in ems if e.get("latest_apk_url")]
    # 已经有图（仓库里探到的更干净）就不再拿 APK 盖掉
    done = set()
    if os.path.exists(RESULT):
        done = set(json.load(open(RESULT, encoding="utf-8")).keys())
    ems = [e for e in ems if e["id"] not in done]
    ems = ems[:limit or None]
    hits = {}

    def work(e):
        last = None
        for base in (e["latest_apk_url"], PROXY + e["latest_apk_url"]):
            try:
                entries = _apk_entries(base)
                ent = pick_launcher(base, entries)
                if not ent:
                    return e["id"], "no-icon"
                data = _entry_bytes(base, ent)
                png, _ = _icon_png_bytes(data, ent["name"])
                if png is None:
                    return e["id"], "not-image"
                open(os.path.join(ICON_DIR, e["id"] + ".png"), "wb").write(png)
                return e["id"], "ok"
            except Exception as ex:
                last = ex
        return e["id"], str(last)[:60]

    with ThreadPoolExecutor(5) as pool:
        for i, (eid, st) in enumerate(pool.map(work, ems), 1):
            if st == "ok":
                hits[eid] = {"url": f"icons/{eid}.png", "via": "apk"}
            print(i, eid, st, flush=True)
    merge(hits)
    print(f"apk 命中 {len(hits)}")


def merge(hits):
    cur = {}
    if os.path.exists(RESULT):
        cur = json.load(open(RESULT, encoding="utf-8"))
    cur.update(hits)
    os.makedirs(os.path.dirname(RESULT), exist_ok=True)
    save(RESULT, cur)
    print(f"累计 {len(cur)} 条")


def _icon_png_bytes(data, name):
    """把 APK 里的图标条目转成 PNG 字节和尺寸；非 PNG/WebP 返回 (None, None)。"""
    if name.lower().endswith(".webp"):
        try:
            from PIL import Image
            im = Image.open(io.BytesIO(data)).convert("RGBA")
            buf = io.BytesIO()
            im.save(buf, "PNG")
            return buf.getvalue(), im.size
        except Exception:
            return None, None
    size = _png_size(data)
    if not size:
        return None, None
    return data, size


def _load_stage_log():
    try:
        return json.load(open(STAGE_LOG, encoding="utf-8"))
    except (FileNotFoundError, ValueError):
        return {}


def cmd_apk_missing(limit, ids):
    """从「active 且 logo_url 为空、有 APK 直链」的条目抽图标，先落暂存区等人工复核。"""
    os.makedirs(STAGE_DIR, exist_ok=True)
    ems = [e for e in load_registry()
           if e.get("status") == "active"
           and not (e.get("logo_url") or "").strip()
           and e.get("latest_apk_url")
           and (not ids or e["id"] in ids)]
    log = _load_stage_log()
    ems = [e for e in ems
           if not (log.get(e["id"], {}).get("status") == "ok"
                   and os.path.exists(os.path.join(STAGE_DIR, e["id"] + ".png")))]
    ems = ems[:limit or None]
    print(f"目标 {len(ems)} 条", flush=True)

    def work(e):
        last = None
        for base in (e["latest_apk_url"], PROXY + e["latest_apk_url"]):
            try:
                entries = _apk_entries(base)
                ent = pick_launcher(base, entries)
                if not ent:
                    return e["id"], {"status": "no-icon"}
                data = _entry_bytes(base, ent)
                png, size = _icon_png_bytes(data, ent["name"])
                if png is None:
                    return e["id"], {"status": "not-image", "entry": ent["name"]}
                w, h = size
                if min(w, h) < 48:
                    return e["id"], {"status": "too-small", "entry": ent["name"], "width": w, "height": h}
                open(os.path.join(STAGE_DIR, e["id"] + ".png"), "wb").write(png)
                return e["id"], {"status": "ok", "entry": ent["name"], "width": w, "height": h, "bytes": len(png)}
            except Exception as ex:
                last = ex
        return e["id"], {"status": "error", "error": f"{type(last).__name__}: {str(last)[:80]}"}

    ok = 0
    with ThreadPoolExecutor(5) as pool:
        for i, (eid, result) in enumerate(pool.map(work, ems), 1):
            log[eid] = result
            save(STAGE_LOG, log)
            if result["status"] == "ok":
                ok += 1
            print(i, eid, result["status"], result.get("width", ""), result.get("height", ""),
                  result.get("entry", "") or result.get("error", ""), flush=True)
    print(f"完成 {len(ems)} 条，暂存 ok {ok} 条，日志 {STAGE_LOG}")


def cmd_sheet_staging():
    """把暂存区里 status=ok 的候选拼成对照表，供人工过目。"""
    from PIL import Image, ImageDraw, ImageFont
    log = _load_stage_log()
    items = [(eid, v) for eid, v in sorted(log.items())
             if v.get("status") == "ok" and os.path.exists(os.path.join(STAGE_DIR, eid + ".png"))]
    if not items:
        sys.exit("暂存区没有候选图")
    out_dir = os.path.join(STAGE_DIR, "sheets")
    os.makedirs(out_dir, exist_ok=True)
    cols, rows, cell = 5, 6, 170
    per = cols * rows
    font = ImageFont.load_default()
    pages = 0
    for page in range((len(items) + per - 1) // per):
        chunk = items[page * per:(page + 1) * per]
        sheet = Image.new("RGB", (cols * cell, rows * (cell + 22)), "white")
        d = ImageDraw.Draw(sheet)
        for j, (eid, meta) in enumerate(chunk):
            p = os.path.join(STAGE_DIR, eid + ".png")
            im = Image.open(p).convert("RGBA")
            im.thumbnail((cell - 16, cell - 16))
            x, y = (j % cols) * cell, (j // cols) * (cell + 22)
            bg = Image.new("RGBA", (cell, cell), (240, 240, 240, 255))
            bg.alpha_composite(im, ((cell - im.width) // 2, (cell - im.height) // 2))
            sheet.paste(bg.convert("RGB"), (x, y))
            d.text((x + 3, y + cell + 2), f"{eid[:20]} {meta.get('width')}x{meta.get('height')}", fill="black", font=font)
        out = os.path.join(out_dir, f"sheet-{page + 1:02d}.png")
        sheet.save(out)
        pages += 1
        print(out, len(chunk))
    print(f"共 {len(items)} 条候选，{pages} 页")


def cmd_sheet(out="icons/contact-sheet.png"):
    from PIL import Image, ImageDraw, ImageFont
    if not os.path.exists(RESULT):
        sys.exit("先跑 --probe 或 --apk")
    data = json.load(open(RESULT, encoding="utf-8"))
    items = []
    for eid, v in data.items():
        p = os.path.join(ROOT, v["url"])
        if os.path.exists(p):
            items.append((eid, p))
    if not items:
        sys.exit("没有已下载的图标")
    cols, cell = 6, 140
    rows = (len(items) + cols - 1) // cols
    canvas = Image.new("RGB", (cols * cell, rows * (cell + 22)), "white")
    d = ImageDraw.Draw(canvas)
    font = ImageFont.load_default()
    for i, (eid, p) in enumerate(items):
        im = Image.open(p).convert("RGBA")
        im.thumbnail((cell - 24, cell - 24))
        x, y = (i % cols) * cell, (i // cols) * (cell + 22)
        bg = Image.new("RGBA", (cell, cell), (247, 247, 247, 255))
        bg.alpha_composite(im, ((cell - im.width) // 2, (cell - im.height) // 2))
        canvas.paste(bg.convert("RGB"), (x, y))
        d.text((x + 6, y + cell + 4), eid[:22], fill="black", font=font)
    canvas.save(os.path.join(ROOT, out))
    print(out, canvas.size, len(items))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--probe", action="store_true")
    ap.add_argument("--apk", action="store_true")
    ap.add_argument("--apk-missing", action="store_true", help="抽 active 且空 logo 的 APK 图标到暂存区")
    ap.add_argument("--sheet", action="store_true")
    ap.add_argument("--sheet-staging", action="store_true", help="把暂存区候选拼成对照表")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--ids", default="")
    a = ap.parse_args()
    if a.probe:
        cmd_probe(a.limit, [x for x in a.ids.split(",") if x])
    elif a.apk:
        cmd_apk(a.limit, [x for x in a.ids.split(",") if x])
    elif a.apk_missing:
        cmd_apk_missing(a.limit, [x for x in a.ids.split(",") if x])
    elif a.sheet:
        cmd_sheet()
    elif a.sheet_staging:
        cmd_sheet_staging()
    else:
        ap.print_help()


if __name__ == "__main__":
    main()
