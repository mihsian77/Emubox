#!/usr/bin/env python3
"""发版到独立发布仓 mihsian77/Emubox-releases。

流程：上传 APK 到 app-latest release → 算 sha256/size → 更新 version.json 对应通道。
可一次写多个通道（--channel 可重复），APK 只上传一次；release.yml 打 tag 后自动调用（双通道）。

用法：
    python3 scripts/publish_app_release.py \
        --apk path/to/EmuBox-1.4.1.apk \
        --version-code 10401999 --version-name 1.4.1 \
        --channel pre --channel stable \
        --notes-file notes.json \
        [--min-supported 10400001] [--release-tag app-latest]

notes.json 格式（与 version.json 的 notes 一致）：
    [{"type": "new", "text": "…"}, {"type": "fix", "text": "…"}]
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import mimetypes
import os
import re
import sys
from datetime import datetime, timezone

import requests

REPO = "mihsian77/Emubox-releases"
API = f"https://api.github.com/repos/{REPO}"
RELEASE_NAME = "EmuBox 最新构建（滚动发布）"


def gh_token() -> str:
    tok = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if tok:
        return tok
    m = re.search(r"oauth_token:\s*(\S+)", open(os.path.expanduser("~/.config/gh/hosts.yml")).read())
    if not m:
        sys.exit("找不到 GitHub token（GITHUB_TOKEN 或 gh 登录态）")
    return m.group(1)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--version-code", type=int, required=True)
    ap.add_argument("--version-name", required=True)
    ap.add_argument("--channel", choices=["pre", "stable"], action="append", default=None,
                    help="目标通道，可重复：--channel pre --channel stable")
    ap.add_argument("--notes-file", help="notes 数组 JSON 文件")
    ap.add_argument("--min-supported", type=int, default=None)
    ap.add_argument("--release-tag", default="app-latest")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()
    channels = args.channel or ["pre"]

    data = open(args.apk, "rb").read()
    sha = hashlib.sha256(data).hexdigest()
    apk_name = os.path.basename(args.apk)
    notes = []
    if args.notes_file:
        notes = json.load(open(args.notes_file, encoding="utf-8"))

    H = {"Authorization": f"Bearer {gh_token()}", "Accept": "application/vnd.github+json"}
    print(f"APK: {apk_name}  size={len(data)}  sha256={sha}")

    if args.dry_run:
        print("[dry-run] 不上传、不写 version.json")
        return 0

    # 1. release 存在则取 id，否则建（预发布，永不进「最新」语义）
    rel = requests.get(f"{API}/releases/tags/{args.release_tag}", headers=H).json()
    if "id" not in rel:
        rel = requests.post(f"{API}/releases", headers=H, json={
            "tag_name": args.release_tag,
            "name": RELEASE_NAME,
            "prerelease": True,
            "draft": False,
            "body": "滚动发布位：App 自动更新的下载源。历史版本见 version.json。",
        }).json()
        if "id" not in rel:
            sys.exit(f"建 release 失败: {rel}")
        print("已建 release", args.release_tag)
    rel_id = rel["id"]
    if rel.get("name") != RELEASE_NAME:
        r = requests.patch(f"{API}/releases/{rel_id}", headers=H, json={"name": RELEASE_NAME})
        if r.status_code != 200:
            sys.exit(f"更新 release 标题失败: {r.status_code} {r.text[:200]}")
        print("已更新 release 标题")

    # 2. 清掉同名旧资产，上传新 APK
    for asset in rel.get("assets", []):
        if asset["name"] == apk_name or asset["name"].endswith(".apk"):
            requests.delete(asset["url"], headers=H)
            print("删除旧资产", asset["name"])
    upload_url = rel["upload_url"].split("{")[0] + f"?name={apk_name}"
    r = requests.post(upload_url, headers={
        **H, "Content-Type": mimetypes.guess_type(apk_name)[0] or "application/octet-stream"
    }, data=data, timeout=300)
    if r.status_code not in (200, 201):
        sys.exit(f"上传 APK 失败: {r.status_code} {r.text[:200]}")
    asset = r.json()
    print("已上传 APK:", asset["browser_download_url"])

    # 3. 更新 version.json 对应通道
    raw = requests.get(f"{API}/contents/version.json", headers=H).json()
    ver = json.loads(base64.b64decode(raw["content"]))
    ver.setdefault("schema", 1)
    entry = {
        "versionCode": args.version_code,
        "versionName": args.version_name,
        "publishedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "minSupported": args.min_supported if args.min_supported is not None else args.version_code,
        "size": len(data),
        "sha256": sha,
        "apk": asset["browser_download_url"],
        "notes": notes,
        "fullNotes": f"https://github.com/{REPO}/releases/tag/{args.release_tag}",
    }
    for ch in channels:
        ver[ch] = entry
    body = json.dumps(ver, ensure_ascii=False, indent=2) + "\n"
    r = requests.put(f"{API}/contents/version.json", headers=H, json={
        "message": f"version.json: {'+'.join(channels)} → {args.version_name}",
        "content": base64.b64encode(body.encode()).decode(),
        "sha": raw["sha"],
        "branch": "main",
    })
    if r.status_code not in (200, 201):
        sys.exit(f"更新 version.json 失败: {r.status_code} {r.text[:200]}")
    print("version.json 已更新:", "+".join(channels), "→", args.version_name)
    return 0


if __name__ == "__main__":
    sys.exit(main())
