#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""刷新 emulator-registry.json 的陈旧元字段：count / updated_at。

背景：入库脚本只改 emulators 数组，顶层 count（停在 853）与 updated_at
（停在 2026-12-10T10:13:39Z）从不刷新。分析方据此判「源更新时间」被误导，
条数对不上（他们报 864，我方数组实测 860）。

规则：
  count      = len(emulators)            （与数组严格一致）
  updated_at = 本次刷新时刻（UTC ISO 8601，Z 结尾）

validate-schema.py 有硬校验：count != len(emulators) 即失败。
本脚本进派生链收尾（build_source_profiles 之后跑），入库/改库后必跑。
"""
import os
import sys
from datetime import datetime, timezone

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jsonio import load, save  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REG = os.path.join(ROOT, "data/emulator-registry.json")


def main():
    d = load(REG)
    n = len(d["emulators"])
    now = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    old_count, old_ts = d.get("count"), d.get("updated_at")
    d["count"] = n
    d["updated_at"] = now
    save(REG, d)
    print(f"count: {old_count} -> {n} | updated_at: {old_ts} -> {now}")


if __name__ == "__main__":
    main()
