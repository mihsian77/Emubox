#!/usr/bin/env python3
"""校验 data/driver-registry.json 与 app/src/main/assets/driver-registry.json 的 schema 完整性。

背景：registry 曾混入排行榜格式条目（Weab-chan）且 StevenMXZ 缺 companion 字段，
App 旧版 parseRegistry 用强制 getString/getJSONArray，任一条目缺字段 → 整个解析
返回 null → 三级加载全失败 → 跌到硬编码兜底 3 源（"源少了一大截"的根因）。
此脚本在 CI 阻止此类坏条目再次进入。

必需字段（与 DriverRegistryRepository.parseRegistry 对应）：
id, name, owner, repo, api_url, gpu_vendor, gpu_arch(数组), gpu_models(数组),
driver_type, companion(数组)
"""
import json
import os
import re
import sys

REQUIRED = ["id", "name", "owner", "repo", "api_url", "gpu_vendor", "gpu_arch",
            "gpu_models", "driver_type", "companion"]
ARRAY_FIELDS = ["gpu_arch", "gpu_models", "companion"]

# 词表（与 App 侧 DriverRegistryRepository 的 MATURITY_ORDER / MALI_ARCH_MAP 对齐）：
# 12-19 审计抓到混用——maturity 混进 mesa / linux-kernel，gpu_arch 混进 G710 / valhall / a6xx，
# gpu_vendor 出现 ARM，repo 写成 owner/repo。统一在这里拦。
VALID_MATURITY = {"stable", "beta", "ci", "alpha", "experimental"}
VALID_GPU_VENDOR = {"adreno", "mali", "xclipse", "any"}
VALID_GPU_ARCH = {"3xx", "6xx", "7xx", "8xx", "bifrost", "valhall-v9", "valhall-v10", "rdna", "generic"}

# 网盘/搬运站一律不能作为分发来源。与 validate-schema.py 同一套词表：
# 驱动区此前只校验字段完整性，漏了来源检查，这里补齐。
NETDISK_RE = re.compile(
    r"(123pan|123684|123865|123912|pan\.baidu\.com|aliyundrive|alipan\.com|"
    r"pan\.quark\.cn|quark\.cn|lanzou[a-z]?\.com|9k9k|huangt\.cn|ctfile|weiyun\.com|"
    r"mega\.nz|mega\.io|mediafire\.com|drive\.google\.com|docs\.google\.com|"
    r"1drv\.ms|onedrive\.live\.com|jianguoyun\.com|pan\.xunlei\.com|115\.com)", re.I)
SOURCE_FIELDS = ["api_url", "homepage", "download_url", "repo_url"]

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FILES = [
    os.path.join(ROOT, "data/driver-registry.json"),
    os.path.join(ROOT, "app", "src", "main", "assets", "driver-registry.json"),
]

def validate(path):
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    repos = data.get("repositories", [])
    errors = []
    for r in repos:
        rid = r.get("id", "?")
        for field in REQUIRED:
            if field not in r:
                errors.append(f"{rid}: 缺字段 {field}")
            elif field in ARRAY_FIELDS and not isinstance(r[field], list):
                errors.append(f"{rid}: {field} 应为数组")
        # 排行榜格式残留字段（不属于 registry schema）检查
        for legacy in ("label", "vendor", "target", "chipset", "priority"):
            if legacy in r:
                errors.append(f"{rid}: 含排行榜格式残留字段 {legacy}")
        # 来源必须是可追溯的官方/社区仓库，网盘与搬运站不算来源
        for field in SOURCE_FIELDS:
            v = r.get(field)
            if isinstance(v, str) and NETDISK_RE.search(v):
                errors.append(f"{rid}: {field} 指向网盘/搬运站，不能作为分发来源：{v[:70]}")
        # 词表与字段形态（12-19 审计补）
        if "/" in (r.get("repo") or ""):
            errors.append(f"{rid}: repo 写成了 owner/repo（应分写 owner 与 repo）：{r.get('repo')}")
        if r.get("maturity") not in VALID_MATURITY:
            errors.append(f"{rid}: maturity 不在词表 {sorted(VALID_MATURITY)}：{r.get('maturity')!r}")
        if r.get("gpu_vendor") not in VALID_GPU_VENDOR:
            errors.append(f"{rid}: gpu_vendor 不在词表 {sorted(VALID_GPU_VENDOR)}：{r.get('gpu_vendor')!r}")
        for a in (r.get("gpu_arch") or []):
            if a not in VALID_GPU_ARCH:
                errors.append(f"{rid}: gpu_arch 值不在词表 {sorted(VALID_GPU_ARCH)}：{a!r}")
        expect = f"https://api.github.com/repos/{r.get('owner')}/{r.get('repo')}/releases"
        if r.get("api_url") != expect:
            errors.append(f"{rid}: api_url 与 owner/repo 不匹配：{r.get('api_url')}（应为 {expect}）")
        # filters 必须是 {分组: [关键词]}；写成数组时 App optJSONObject 拿不到 → 过滤静默失效
        # （2026-12-21 抓到 mesa-for-android-container 等 4 条写成 ["mali"]，Turnip 混进 Mali 区）
        if "filters" in r:
            flt = r.get("filters")
            if not isinstance(flt, dict):
                errors.append(f"{rid}: filters 应为对象 {{分组: [关键词]}}，不能是 {type(flt).__name__}")
            else:
                for k, v in flt.items():
                    if not isinstance(v, list) or any(not isinstance(x, str) for x in v):
                        errors.append(f"{rid}: filters[{k!r}] 应为字符串数组")
        if "strict_filter" in r and not isinstance(r.get("strict_filter"), bool):
            errors.append(f"{rid}: strict_filter 应为布尔值")
        for field in ("asset_includes", "asset_excludes"):
            if field in r:
                val = r.get(field)
                if not isinstance(val, dict):
                    errors.append(f"{rid}: {field} 应为对象 {{分组: [关键词]}}")
                else:
                    for k, v in val.items():
                        if not isinstance(v, list) or any(not isinstance(x, str) for x in v):
                            errors.append(f"{rid}: {field}[{k!r}] 应为字符串数组")
        # 厂商与架构不能跨系（mali 配 bifrost/valhall、xclipse 配 rdna、adreno 配 3/6/7/8xx）
        _vendor = r.get("gpu_vendor")
        _arch = r.get("gpu_arch") or []
        _allowed = {
            "adreno": {"3xx", "6xx", "7xx", "8xx", "generic"},
            "mali": {"bifrost", "valhall-v9", "valhall-v10", "generic"},
            "xclipse": {"rdna", "generic"},
            "any": VALID_GPU_ARCH,
        }.get(_vendor)
        if _allowed is not None:
            bad = [a for a in _arch if a not in _allowed]
            if bad:
                errors.append(f"{rid}: gpu_vendor={_vendor} 与 gpu_arch 跨系：{bad}")
    # 同一批驱动条目 id 不能重复（跨仓同源拆条时用不同 id，如 droiddeck-nonadreno / droiddeck-radv-xclipse）
    _seen = set()
    for r in repos:
        rid = r.get("id")
        if rid in _seen:
            errors.append(f"重复 id：{rid}")
        _seen.add(rid)
    return repos, errors

def main():
    failed = False
    for path in FILES:
        if not os.path.exists(path):
            print(f"SKIP {path} 不存在")
            continue
        repos, errors = validate(path)
        if errors:
            failed = True
            print(f"FAIL {path} ({len(repos)} 条目):")
            for e in errors[:20]:
                print(f"  - {e}")
        else:
            print(f"OK   {path} ({len(repos)} 条目全部通过)")
    sys.exit(1 if failed else 0)

if __name__ == "__main__":
    main()
