#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""按分区派生二级分类，落到 subcategory 字段。

背景：三级筛选的中间层原来统一用 platform_families，但只有「主机模拟」和
「原生移植」两个分区是按机器谱系划分的；另外两个分区套同一张表会失效：

  windows-compat 50 条 -> 49 条都落 pc 一族，二级只有 1 个 chip，被「少于 3 族隐藏」吞掉
  frontend-tool  32 条 -> 22 条无家族（multi / terminal 不入家族），
                          剩下 10 条被按「服务的主机」归类（PS5 工具落索尼系），语义错位

所以二级轴按分区换：
  console-emulation  平台家族（platform_families 首家族；无家族退 platforms[0]）
  native-port        平台家族（同上）
  windows-compat     容器方案（winlator / gamehub / bannerhub / 其他容器 / 启动器工具 / 桌面版）
  frontend-tool      类型（frontend / tool / emulator）
  terminal-env       提供什么（终端应用 / Linux 环境 / 显示服务，TERMINAL_RULES）
  vn-engine          类型（engine / emulator，直接用 kind——量小不另造词）

S2-4 起全覆盖 853 条：主机模拟/原生移植原来留空（二级用 platformFamilies 列表），
现在也写主家族进 subcategory，让「二级分类」字段成为完整的单值分类标签
（平台家族列表仍在 platform_families，供 UI 多家族 chips 使用）。

windows-compat 的归组靠 id+name 正则，命中不了就按 runtime 落桌面版；
正则覆盖不到的新条目会在末尾报「未归组」，不静默塞进 other。
"""
import os
import re

from jsonio import load, save

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REG = os.path.join(ROOT, "data/emulator-registry.json")

# windows-compat：按 id+name 匹配，顺序即优先级（winlator 改版常带别的词）
COMPAT_RULES = [
    ("winlator", r"winlator|winlite|wb64|skynet"),
    ("gamehub", r"gamehub"),
    ("bannerhub", r"bannerhub"),
    ("mobox", r"mobox"),
    ("other-container", r"gamenative|winnative|winhub|emucorep|steamlator|micewine|box64droid|exagear"),
    ("launcher-tool", r"droiddeck|malibridge|panplay|panprobe"),
]

# 新收条目里没有共同关键词的容器/桌面方案，按 id 显式登记（比放宽正则安全）
EXTRA_OTHER = {
    "worstpossibleuserlol-wincore", "cobrabm12-fexdroid", "tedin7-pons",
    "daryan044-tessera-linux", "beauty114514-trierarch-app", "droidtop-droidtop",
    # 11-16 分类错位修复迁入（容器跑 Windows，正则无关键词）
    "afeimod-linbox-winemu", "horizonemuteam-horizon-emu",
    # 12-13 收录：Galgame/足球经理启动器，正则无关键词
    "anderwer-torii", "zaoo-star-csm25-mobile",
    # 12-22 收录：安卓原生 x86 JIT/HLE 跑 D3D8 Windows 游戏，不走 Wine/容器
    "deivid22srk-mdg-emu",
    # 名称无关键词的相邻方案（GameNative、AVF 虚拟机、Vulkan 桥、dArkOS 移植）
    "yorudev-ryland-wowforeverywhere", "nanofuxion-hyperwin",
    "zolotvok-blobferry", "davizerascript-winlator-rk3326-darkos",
}

# 名字里不带 winlator 字样、但确实是 Winlator 分支的条目。
# WinXclipse 面向三星 Xclipse GPU，id/name 都只有 xclipse，靠正则归不进容器组；
# 放 EXTRA_OTHER 会归错成「其它容器」，所以单独列一张表。
EXTRA_WINLATOR = {"avavo-winxclipse", "oneplus5elite-winscaler", "ald3b4r4n-zomb1", "the412banner-bannerlator"}

# frontend-tool：直接用 kind，不另造词
FRONTEND_KINDS = {"frontend", "tool", "emulator"}

# vn-engine：同样直接用 kind（量小，引擎/运行器两类够用）
VN_KINDS = {"engine", "emulator", "tool"}

# terminal-env：按「提供什么」分三组。id+name 正则，顺序即优先级；
# 都命不中的是 Termux 系本体（终端应用），默认落 terminal-app。
# 显示服务先于 Linux 环境判：termux-x11 不要落进 proot 组。
TERMINAL_RULES = [
    ("display-svc", r"x11|wayland|anland"),
    ("linux-env", r"proot|chroot|linuxdeploy|ubuntu|ezbox|ternux|droiddeck|linuxhub"),
]


def terminal_group(e):
    s = f"{e.get('id', '')} {e.get('name', '')}".lower()
    for key, pat in TERMINAL_RULES:
        if re.search(pat, s):
            return key
    return "terminal-app"


def compat_group(e):
    if e.get("id") in EXTRA_OTHER:
        return "other-container"
    if e.get("id") in EXTRA_WINLATOR:
        return "winlator"
    # runtime 已是 winlator 的条目按容器组兜底，避免名字没关键词就掉进未归组
    if e.get("runtime") == "winlator":
        return "winlator"
    s = f"{e.get('id', '')} {e.get('name', '')}".lower()
    for key, pat in COMPAT_RULES:
        if re.search(pat, s):
            return key
    # PlayDen 是「在越狱 PS5 上跑 Windows 游戏」，产物形态同桌面端：手机装不了
    if e.get("runtime") in ("desktop", "ps5-homebrew"):
        return "desktop"
    return None


def main():
    d = load(REG)

    stat = {}
    ungrouped = []
    for e in d["emulators"]:
        section = e.get("section")
        sub = None
        if section == "windows-compat":
            sub = compat_group(e)
            if sub is None:
                ungrouped.append(f"{e['id']} ({e.get('runtime')})")
        elif section == "frontend-tool":
            kind = e.get("kind")
            if kind in FRONTEND_KINDS:
                sub = kind
            else:
                ungrouped.append(f"{e['id']} (kind={kind})")
        elif section in ("console-emulation", "native-port"):
            # 二级轴=平台家族。多家族条目取主家族（platform_families 按 platforms
            # 顺序派生，首个即主家族）；无家族（multi/adventure 等形态值）退 platforms[0]。
            fams = e.get("platform_families") or []
            if fams:
                sub = fams[0]
            elif e.get("platforms"):
                sub = e["platforms"][0]
            else:
                ungrouped.append(f"{e['id']} (无家族无平台)")
        elif section == "terminal-env":
            sub = terminal_group(e)
        elif section == "vn-engine":
            kind = e.get("kind")
            if kind in VN_KINDS:
                sub = kind
            else:
                ungrouped.append(f"{e['id']} (kind={kind})")
        elif section == "ios-compat":
            # 2026-12-13 新增分区：二级轴=被运行平台，单值恒为 ios
            sub = "ios"
        elif section == "macos-compat":
            sub = "macos"
        else:
            ungrouped.append(f"{e['id']} (未知分区 {section})")

        if sub:
            e["subcategory"] = sub
            stat[(section, sub)] = stat.get((section, sub), 0) + 1
        else:
            e.pop("subcategory", None)

    if ungrouped:
        print("!! 未归组条目（需补规则）：")
        for x in ungrouped:
            print("   ", x)
        raise SystemExit(1)

    # 与其余三个派生脚本一致：写回走 jsonio，格式跟着文件现状走
    # （详见 derive_platform_families.py 注释）。
    save(REG, d)

    filled = sum(1 for e in d["emulators"] if e.get("subcategory"))
    print(f"已写入 {filled}/{len(d['emulators'])} 条 subcategory（全分区覆盖）")
    for (section, sub), n in sorted(stat.items(), key=lambda kv: (kv[0][0], -kv[1])):
        print(f"  {section:<18}{sub:<18}{n}")


if __name__ == "__main__":
    main()
