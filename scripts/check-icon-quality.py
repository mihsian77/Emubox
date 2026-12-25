#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""图标质量与来源报告：结构问题报错，画质与重复图只给提示。

用法：
    python3 scripts/check-icon-quality.py [--json]

检查项：
- icons/*.png 与 icons/resolved.json 是否一一对应（结构问题，退出码 1）
- 小于 144px 的源图（App 本地图标按 144px 生成，会偏糊）
- 内容哈希重复的图标分组（同上游/分支共用不算错，仅供人工判断）
- 早期批量导入、只有批次级记录的 legacy 来源
- registry 中 logo_url 为空的条目数
"""
import argparse
import collections
import hashlib
import json
import os
import struct
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ICON_DIR = os.path.join(ROOT, "icons")
RESOLVED = os.path.join(ICON_DIR, "resolved.json")
REGISTRY = os.path.join(ROOT, "data", "emulator-registry.json")
LOW_RES = 144


def icon_size(path):
    """优先用 Pillow；未安装时退回 PNG/JPEG/WebP 文件头解析，保证 CI 无额外依赖。"""
    try:
        from PIL import Image
        with Image.open(path) as im:
            return im.size
    except ImportError:
        pass
    except Exception:
        return None
    try:
        with open(path, "rb") as f:
            data = f.read(64)
        if data[:8] == b"\x89PNG\r\n\x1a\n" and data[12:16] == b"IHDR":
            return struct.unpack(">II", data[16:24])
        if data[:2] == b"\xff\xd8":
            with open(path, "rb") as f:
                f.seek(2)
                while True:
                    b = f.read(1)
                    if not b:
                        return None
                    if b != b"\xff":
                        continue
                    marker = f.read(1)
                    while marker == b"\xff":
                        marker = f.read(1)
                    if not marker:
                        return None
                    m = marker[0]
                    if m in (0xd8, 0xd9) or 0xd0 <= m <= 0xd7:
                        continue
                    seg = f.read(2)
                    if len(seg) < 2:
                        return None
                    length = struct.unpack(">H", seg)[0]
                    if m in (0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb, 0xcd, 0xce, 0xcf):
                        body = f.read(5)
                        if len(body) == 5:
                            h, w = struct.unpack(">HH", body[1:5])
                            return w, h
                        return None
                    f.seek(length - 2, 1)
        if data[:4] == b"RIFF" and data[8:12] == b"WEBP" and data[12:16] == b"VP8X":
            w = 1 + int.from_bytes(data[24:27], "little")
            h = 1 + int.from_bytes(data[27:30], "little")
            return w, h
    except OSError:
        pass
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--json", action="store_true", help="输出 JSON")
    args = ap.parse_args()

    pngs = sorted(f[:-4] for f in os.listdir(ICON_DIR) if f.endswith(".png"))
    resolved = json.load(open(RESOLVED, encoding="utf-8"))
    registry = json.load(open(REGISTRY, encoding="utf-8"))["emulators"]

    missing_provenance = sorted(set(pngs) - set(resolved))
    missing_files = sorted(set(resolved) - set(pngs))

    low_res, size_buckets = [], collections.Counter()
    by_hash = collections.defaultdict(list)
    for eid in pngs:
        path = os.path.join(ICON_DIR, eid + ".png")
        size = icon_size(path)
        if size:
            w, h = size
            size_buckets[f"{w}x{h}"] += 1
            if min(w, h) < LOW_RES:
                low_res.append({
                    "id": eid, "width": w, "height": h,
                    "via": resolved.get(eid, {}).get("via") or "missing",
                })
        digest = hashlib.sha256(open(path, "rb").read()).hexdigest()[:12]
        by_hash[digest].append(eid)

    duplicate_groups = [
        {"hash": digest, "ids": ids}
        for digest, ids in sorted(by_hash.items(), key=lambda kv: -len(kv[1]))
        if len(ids) > 1
    ]
    legacy = sorted(k for k, v in resolved.items() if v.get("via") == "legacy")
    empty_logo = sum(1 for e in registry if not (e.get("logo_url") or "").strip())

    report = {
        "icons": len(pngs),
        "resolved": len(resolved),
        "structural_errors": {
            "png_without_provenance": missing_provenance,
            "provenance_without_png": missing_files,
        },
        "low_res_under_144": low_res,
        "size_buckets": dict(size_buckets.most_common()),
        "duplicate_hash_groups": duplicate_groups,
        "legacy_count": len(legacy),
        "legacy_ids": legacy,
        "registry_empty_logo_count": empty_logo,
    }

    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=2))
    else:
        print(f"图标 {len(pngs)} 张，来源记录 {len(resolved)} 条")
        if missing_provenance:
            print(f"[结构] 有 PNG 无来源记录：{', '.join(missing_provenance)}")
        if missing_files:
            print(f"[结构] 有来源记录无 PNG：{', '.join(missing_files)}")
        print(f"小于 {LOW_RES}px：{len(low_res)} 张")
        for x in low_res:
            print(f"  - {x['id']} {x['width']}x{x['height']} ({x['via']})")
        print(f"重复哈希分组：{len(duplicate_groups)} 组")
        for g in duplicate_groups[:8]:
            print(f"  - {g['hash']} x{len(g['ids'])}: {', '.join(g['ids'][:6])}"
                  + (" ..." if len(g['ids']) > 6 else ""))
        if len(duplicate_groups) > 8:
            print(f"  ... 其余 {len(duplicate_groups) - 8} 组加 --json 查看")
        print(f"legacy 批次来源：{len(legacy)} 条")
        print(f"registry 空 logo_url：{empty_logo} 条")
        print(f"尺寸分布：{dict(size_buckets.most_common())}")

    if missing_provenance or missing_files:
        sys.exit(1)


if __name__ == "__main__":
    main()