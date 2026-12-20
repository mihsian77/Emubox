#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 registry 拆成「首屏索引 + 按需详情」。

背景：data/emulator-registry.json 3.2MB，其中 91% 是 `releases`（每条 5 个版本 ×
assets 列表）。App 首屏只用到卡片上的十几二十个字段，却要先把 3MB 下完。

拆分后：
  data/emulator-index.json        首屏：卡片 + 筛选 + 排序需要的字段，目标 < 400KB
  emulator-details-N.json    详情：releases / 更新日志 / 构建列表，8 片，进详情页只拉一片
  app/src/main/assets/emulator-offline.json  离线兜底，内容同 index

索引里每条带 `detail_shard`，App 直接读，不用自己算哈希（算错就对不上片）。
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import derive_apk_tag  # noqa: E402

from jsonio import save

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "data/emulator-registry.json")
INDEX = os.path.join(ROOT, "data/emulator-index.json")
SHARD_TPL = os.path.join(ROOT, "data/emulator-details-{}.json")
OFFLINE = os.path.join(ROOT, "app", "src", "main", "assets", "emulator-offline.json")

SHARDS = 8

# 首屏要用的字段。判断标准：列表卡片、筛选、排序、以及不点进去就能看到的信息。
INDEX_FIELDS = [
    "id", "name", "name_zh", "category", "section", "family", "family_label", "owner",
    "repo", "repo_url", "homepage", "description", "summary", "logo_url",
    "official", "source", "kind", "runtime", "platforms", "hosts", "status",
    "needs_review", "method", "latest_tag", "latest_date", "channel",
    "latest_apk_name", "latest_apk_url", "latest_apk_size", "latest_apk_tag",
    "stars", "forks", "watchers", "downloads_total", "downloads_latest",
    "downloads_basis", "download_url", "download_kind", "distribution",
    "note", "repo_status", "dead", "dead_reason", "pushed_at",
    # 二级分类用：8 个硬件家族，由 platforms 派生
    "platform_families",
    # 二级分类的另一种轴：windows-compat 按容器方案、frontend-tool 按类型，
    # 由 scripts/derive_subcategory.py 派生（这两个分区套平台家族会失效）
    "subcategory",
    # 产物构成：列表卡片右上角「有 3 个可安装包」的标记、详情页产物清单、
    # 「只看能直接装的」筛选都靠它。以前只在主库里、没下沉，App 侧等于没有。
    "artifacts", "android_ready", "android_ready_source",
]

# 只有点进详情页才需要的
DETAIL_FIELDS = ["releases", "latest_body", "builds", "community_sources",
                 "license", "topics"]


def dump(path, obj, indent=None):
    # 写回走 jsonio：内容没变就不落盘，分片不会因为「重跑一次」而全部换 mtime
    save(path, obj, indent=indent)
    return os.path.getsize(path)


def main():
    doc = json.load(open(SRC, encoding="utf-8"))
    ems = doc.get("emulators") or []
    if not ems:
        sys.exit("registry 为空")

    # 稳定分片：按 id 排序后轮转，同一批数据每次生成的分片内容一致，
    # 避免「内容没变但每个分片都变了」让缓存全部失效。
    order = sorted(range(len(ems)), key=lambda i: ems[i]["id"])
    shard_of = {}
    for n, i in enumerate(order):
        shard_of[ems[i]["id"]] = n % SHARDS

    index_entries, shards = [], {k: {} for k in range(SHARDS)}
    for e in ems:
        item = {k: e[k] for k in INDEX_FIELDS if k in e}
        # 下载包归属版本按 URL 反查，不信 registry 里存的值：
        # 旧数据里这一栏是手工补的，和 URL 对不上时详情页会弹出错误的版本提示。
        item["latest_apk_tag"] = derive_apk_tag(e.get("latest_apk_url"), e.get("releases"))
        detail = {k: e[k] for k in DETAIL_FIELDS if k in e}
        # 没有详情字段的条目（如 dead 的 rupeex-rupeex）不进分片；detail_shard 写 -1，
        # 别让 App 拉一片必然查不到的详情（loadDetail 见到负值会直接返回）。
        item["detail_shard"] = shard_of[e["id"]] if detail else -1
        index_entries.append(item)
        if detail:
            shards[shard_of[e["id"]]][e["id"]] = detail

    index_doc = {
        "schema": 2,
        "updated_at": doc.get("updated_at") or "",
        "count": len(index_entries),
        "detail_shards": SHARDS,
        "emulators": index_entries,
    }
    size_index = dump(INDEX, index_doc)

    total_detail = 0
    for k in range(SHARDS):
        if not shards[k]:
            continue
        total_detail += dump(SHARD_TPL.format(k), {"shard": k, "details": shards[k]})

    # 离线兜底：App 首启无网时用，字段与 index 一致但去掉 detail_shard
    offline = [{k: v for k, v in e.items() if k != "detail_shard"} for e in index_entries]
    os.makedirs(os.path.dirname(OFFLINE), exist_ok=True)
    size_offline = dump(OFFLINE, {"schema": 2, "emulators": offline})

    src_size = os.path.getsize(SRC)
    kb = lambda n: f"{n / 1024:.0f}KB"
    print(f"源文件      {kb(src_size)} / {len(ems)} 条")
    print(f"index       {kb(size_index)}  (首屏，{len(index_entries)} 条)")
    print(f"details     {kb(total_detail)}  分 {SHARDS} 片，最大 "
          f"{kb(max(os.path.getsize(SHARD_TPL.format(k)) for k in range(SHARDS) if shards[k]))}")
    print(f"offline     {kb(size_offline)}  assets 兜底")
    print(f"首屏流量    {kb(src_size)} → {kb(size_index)} "
          f"（-{100 - size_index * 100 // src_size}%）")


if __name__ == "__main__":
    main()
