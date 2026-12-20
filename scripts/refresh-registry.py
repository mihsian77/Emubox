#!/usr/bin/env python3
"""刷新 data/driver-registry.json 与 catalog/catalog.json 的仓库活跃度元数据。

- 提取两个文件中所有 GitHub 仓库（apiUrl / manifestUrl 解析 owner/repo）
- 用 GITHUB_TOKEN 拉取 pushed_at + stargazers_count
- 写回 registry 的 updated_at/stars 与 catalog 的 updatedAt/stars
- 无变化时静默退出（exit 0），有变化时由调用方提交

用法：GITHUB_TOKEN=xxx python3 scripts/refresh-registry.py
"""
import json
import os
import re
import sys
import time
from datetime import datetime, timezone

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import DRIVER_BODY_LIMIT, clip_body  # noqa: E402
from jsonio import save, sniff  # noqa: E402
import urllib.request

TOKEN = os.environ.get("GITHUB_TOKEN", "")
if not TOKEN:
    print("缺少 GITHUB_TOKEN", file=sys.stderr)
    sys.exit(1)

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REGISTRY = os.path.join(REPO_ROOT, "data/driver-registry.json")
REGISTRY_ASSETS = os.path.join(REPO_ROOT, "app", "src", "main", "assets", "driver-registry.json")
CATALOG = os.path.join(REPO_ROOT, "catalog", "catalog.json")

OWNER_REPO_RE = re.compile(
    r"(?:github\.com|raw\.githubusercontent\.com)/(?:repos/)?([^/]+)/([^/]+?)(?:/|$)",
    re.I,
)


def extract_owner_repo(url: str):
    m = OWNER_REPO_RE.search(url or "")
    return (m.group(1), m.group(2)) if m else None


def fetch_repo_meta(owner: str, repo: str, retries: int = 3):
    # 返回 (pushed_at, stars, releases)；releases 列表供按条目 filters 选 latest_tag。
    def api_get(url):
        req = urllib.request.Request(url, headers={
            "Authorization": f"Bearer {TOKEN}",
            "Accept": "application/vnd.github+json",
            "User-Agent": "emubox-registry-refresh",
        })
        with urllib.request.urlopen(req, timeout=15) as resp:
            return json.loads(resp.read().decode("utf-8"))
    for attempt in range(retries):
        try:
            releases = []
            try:
                rels = api_get(f"https://api.github.com/repos/{owner}/{repo}/releases?per_page=100")
                if isinstance(rels, list):
                    releases = [r for r in rels if not r.get("draft")]
            except Exception:
                releases = []
            d = api_get(f"https://api.github.com/repos/{owner}/{repo}")
            pushed = d.get("pushed_at", "")
            stars = d.get("stargazers_count")
            if pushed and stars is not None:
                return pushed, int(stars), releases
        except Exception as e:
            if attempt < retries - 1:
                time.sleep(2 * (attempt + 1))
            else:
                print(f"  失败 {owner}/{repo}: {e}", file=sys.stderr)
    return None


def release_search_text(r):
    parts = [r.get("name") or "", r.get("tag_name") or ""]
    parts += [a.get("name") or "" for a in r.get("assets", [])]
    return " ".join(parts).lower()


def release_effective_date(r):
    # 有的仓库 release 原地替换（published_at 不变，asset.updated_at 变）→ 取资产更新时间
    dates = [a.get("updated_at") for a in r.get("assets", []) if a.get("updated_at")]
    return max(dates) if dates else (r.get("published_at") or r.get("created_at") or "")


def pick_latest(releases, patterns):
    """按条目 filters 选最新 release：非预发布优先，全为预发布则取最新预发布。"""
    rels = [r for r in releases if not r.get("draft")]
    if not rels:
        return None
    if patterns:
        cand = [r for r in rels
                if any(p.lower() in release_search_text(r) for p in patterns)]
        if cand:
            rels = cand
    # Android 侧驱动只取 ARM 包：amd64/x86_64 构建不能当 latest
    # （mesa-for-android-container 曾把 panvk-...-r1-amd64 当 latest，ARM64 包在
    # 不带 -amd64 的同版本里；过滤规则=出现 amd64/x86_64 且无 arm64/aarch64 的跳过）。
    def is_x86_only(r):
        t = release_search_text(r)
        return (("amd64" in t or "x86_64" in t)
                and not ("arm64" in t or "aarch64" in t))
    arm_rels = [r for r in rels if not is_x86_only(r)]
    if arm_rels:
        rels = arm_rels
    nonpre = [r for r in rels if not r.get("prerelease")]
    pool = nonpre or rels
    return max(pool, key=lambda r: (release_effective_date(r), r.get("published_at") or ""))


def entry_patterns(r):
    flt = r.get("filters")
    if isinstance(flt, dict):
        out = []
        for v in flt.values():
            if isinstance(v, list):
                out += [str(x) for x in v]
        return out
    if isinstance(flt, list):
        return [str(x) for x in flt]
    return []


def iso_to_epoch(iso: str):
    try:
        ts = time.mktime(time.strptime(iso.replace("Z", "GMT"), "%Y-%m-%dT%H:%M:%S%Z"))
        return int(ts * 1000)
    except Exception:
        return 0


def collect_repos(registry, catalog):
    repos = {}
    for r in registry.get("repositories", []):
        or_ = extract_owner_repo(r.get("api_url", ""))
        if or_:
            repos.setdefault(or_, []).append(("registry", r["id"]))
    for s in catalog.get("turnipSources", []) + catalog.get("qualcommSources", []):
        or_ = extract_owner_repo(s.get("apiUrl", ""))
        if or_:
            repos.setdefault(or_, []).append(("catalog", s["id"]))
    for s in catalog.get("componentSources", []):
        or_ = extract_owner_repo(s.get("manifestUrl", ""))
        if or_:
            repos.setdefault(or_, []).append(("catalog", s["id"]))
    return repos


def main():
    registry = json.load(open(REGISTRY, encoding="utf-8"))
    catalog = json.load(open(CATALOG, encoding="utf-8"))

    repos = collect_repos(registry, catalog)
    print(f"收集到 {len(repos)} 个仓库")
    meta = {}
    for or_ in repos:
        v = fetch_repo_meta(*or_)
        if v:
            pushed, stars, releases = v
            meta[f"{or_[0].lower()}/{or_[1].lower()}"] = {
                "pushed": pushed, "stars": stars, "releases": releases,
            }
        time.sleep(0.1)
    print(f"拉取成功 {len(meta)}/{len(repos)}")

    changed = False

    def meta_for(url):
        or_ = extract_owner_repo(url)
        if not or_:
            return None
        return meta.get(f"{or_[0].lower()}/{or_[1].lower()}")

    # registry
    for r in registry.get("repositories", []):
        m = meta_for(r.get("api_url", ""))
        if not m:
            continue
        pushed = m["pushed"]
        stars = m["stars"]
        rel = pick_latest(m["releases"], entry_patterns(r))
        if rel:
            latest_tag = rel.get("tag_name", "")
            latest_date = rel.get("published_at", "")
            latest_body = clip_body(rel.get("body"), DRIVER_BODY_LIMIT)
            updated = latest_date or pushed
        else:
            latest_tag = latest_date = latest_body = ""
            updated = pushed
        if r.get("updated_at") != updated:
            r["updated_at"] = updated
            changed = True
        if int(r.get("stars", 0)) != stars:
            r["stars"] = stars
            changed = True
        # 驱动更新提示：按条目 filters 匹配后的 latest release（混装仓库不再一律取全仓最新）
        if r.get("latest_tag") != latest_tag:
            r["latest_tag"] = latest_tag
            changed = True
        if r.get("latest_date") != latest_date:
            r["latest_date"] = latest_date
            changed = True
        if r.get("latest_body") != latest_body:
            r["latest_body"] = latest_body
            changed = True

    # catalog
    for s in catalog.get("turnipSources", []) + catalog.get("qualcommSources", []):
        m = meta_for(s.get("apiUrl", ""))
        if not m:
            continue
        pushed = m["pushed"]
        stars = m["stars"]
        if s.get("updatedAt") != iso_to_epoch(pushed):
            s["updatedAt"] = iso_to_epoch(pushed)
            changed = True
        if int(s.get("stars", 0)) != stars:
            s["stars"] = stars
            changed = True
    for s in catalog.get("componentSources", []):
        m = meta_for(s.get("manifestUrl", ""))
        if not m:
            continue
        pushed = m["pushed"]
        if s.get("updatedAt") != iso_to_epoch(pushed):
            s["updatedAt"] = iso_to_epoch(pushed)
            changed = True

    if not changed:
        print("无变化，跳过提交")
        return

    # 顶层 updated_at 此前从不随刷新更新（曾停更在 12-09，而条目里已刷到 12-18）——随内容变化一并刷新
    registry["updated_at"] = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    # 三份都走 jsonio。assets 副本与 data 主库必须字节一致（App 读的是副本），
    # 所以两份共用同一个 style：各自嗅探的话，副本一旦被旧格式污染就永远对不齐。
    style = sniff(REGISTRY)
    save(REGISTRY, registry, style=style)
    save(REGISTRY_ASSETS, registry, style=style)
    save(CATALOG, catalog)
    print("已更新 registry/catalog（含 assets 副本）")


if __name__ == "__main__":
    main()
