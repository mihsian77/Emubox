#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""法律风险巡检：扫描注册表里与 Citron 451 同构的暴露特征。

背景（宏观分析 2026-12-11 定的 P0）：Citron 两条被 GitHub 以 451 法律理由移除，
是本库唯一直接归零的风险源。注册表收录条目里存在同构暴露面，此前只有
note 字段的零散提示，没有系统性巡检。本脚本把暴露面分成三档：

  A 商业数据再分发（最直接）：预配置游戏合集 / 模组包带版权数据 / 商业软件改版 /
    反编译商业源码——分发行为本身就是侵权暴露，与项目好坏无关。
  B 任天堂执法高危族：Switch 世代模拟器与 Yuzu/Citra 血统改名包——
    任天堂是唯一在持续执法的厂商（Yuzu 2024-03、Ryujinx 2024-10、Citron 451）。
    族内条目不是「有罪」，是「执法成本最低的目标」。
  C 已标记失效：dead_reason/描述里带 DMCA / 451 / 法律字样的条目（已爆雷的留痕）。

产出 data/legal-risk-report.json + 控制台清单。用途：
  1. 新收条目前跑一遍，A 档命中要么不收要么收了标 needs_review；
  2. B 档清单是「一夜归零」的暴露面清单，发布/宣传决策（不做 Switch 首推位）的依据；
  3. C 档核对 dead_reason 是否已标全。

用法：python3 scripts/audit_legal_risk.py [--tier A|B|C|all]
"""
import json
import os
import re
import sys

from jsonio import load, save

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REG = os.path.join(ROOT, "data/emulator-registry.json")
OUT = os.path.join(ROOT, "data/legal-risk-report.json")

# A 档：分发行为本身的暴露（regex 打在 id+name+description+note 上）。
# 注意不收「自备游戏文件 / ISO 导入 / bring your own」——那是 BYO 合规免责模式
# （数据由用户提供，分发的只是运行时），反而是低风险标志。
TIER_A = [
    # 数据再分发：包里带版权游戏数据/模组数据——最直接的侵权暴露。
    # 「预配置」必须带游戏限定：Box64Droid 的 "preconfigured rootfs" 是运行环境不是游戏数据。
    ("game-data-pack", r"版权数据|游戏合集|预配置.{0,4}游戏|模组包|mod\s*包|preconfigured\s+games?|games?[- ]?pack"),
    # 商业底座再分发：拿商业软件改版/重分发（Exagear 系）
    ("proprietary-base", r"基于商业软件|exagear"),
    # 逆向衍生：描述里明写反编译/decompiled 的条目——衍生作品风险，看是否 BYO 免责。
    # 不收「静态重编译/recomp」泛词：338 条原生移植都是这个方法，全量打标等于没标。
    ("reverse-engineered", r"反编译|decompiled"),
]

# B 档：任天堂执法高危族（按 id/name 命中族名；家族聚合避免逐条误伤）
TIER_B_FAMILY = re.compile(
    r"yuzu|ryujinx|citron|sudachi|torzu|sumi|skyline|azahar|citra|eden|"
    r"lime3ds|azaharplus|suyu|nyuzu|zenith|nuzu|tsumi", re.I)

# C 档：已标记失效的法律留痕
TIER_C = re.compile(r"dmca|451|法律|takedown|下架|removed by github", re.I)


def entry_text(e):
    return " ".join(str(e.get(k) or "") for k in
                    ("id", "name", "name_zh", "description", "summary", "note", "dead_reason")).lower()


def main():
    only = sys.argv[1] if len(sys.argv) > 1 else "all"
    d = load(REG)
    emus = d["emulators"]
    report = {
        "scanned": len(emus),
        "tier_a": [], "tier_b": [], "tier_c": [],
    }

    for e in emus:
        text = entry_text(e)
        # A 档：命中标记 + 类别（逆向衍生类附 BYO 免责核对）
        for cls, pat in TIER_A:
            if re.search(pat, text, re.I):
                byo = bool(re.search(r"自备|自带游戏|需自备|game\s*dump|bring your own|own game", text, re.I))
                report["tier_a"].append({
                    "id": e["id"], "class": cls, "repo": e.get("repo"),
                    "needs_review": e.get("needs_review"),
                    "byo_disclaimer": byo,
                    "hint": (e.get("description") or "")[:80],
                })
                break  # 一条只记最高命中的一类
        # B 档：族名命中（含 community-archive 改名包优先——无源码可查的最脆）
        if TIER_B_FAMILY.search(text):
            report["tier_b"].append({
                "id": e["id"], "repo": e.get("repo"),
                "source": e.get("source"), "status": e.get("status"),
                "family": e.get("family"),
            })
        # C 档：法律留痕
        if e.get("dead") and TIER_C.search(text):
            report["tier_c"].append({
                "id": e["id"], "dead_reason": e.get("dead_reason"),
            })

    save(OUT, report)

    def show(name, rows, limit=30):
        print(f"\n== {name}：{len(rows)} 条 ==")
        for r in rows[:limit]:
            print("  ", json.dumps(r, ensure_ascii=False)[:130])
        if len(rows) > limit:
            print(f"   … 其余 {len(rows) - limit} 条见 {OUT}")

    if only in ("all", "A"):
        show("A 商业数据再分发（最直接暴露）", report["tier_a"])
    if only in ("all", "B"):
        # B 档按族聚合报数
        fams = {}
        for r in report["tier_b"]:
            fams.setdefault(r.get("family") or r["id"], []).append(r["id"])
        print(f"\n== B 任天堂执法高危族：{len(report['tier_b'])} 条 / {len(fams)} 族 ==")
        for fam, ids in sorted(fams.items(), key=lambda kv: -len(kv[1]))[:15]:
            print(f"   {fam}: {len(ids)} 条")
    if only in ("all", "C"):
        show("C 已标记法律失效", report["tier_c"])
    print(f"\n报告写入 {OUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
