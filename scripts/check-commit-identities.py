#!/usr/bin/env python3
"""提交身份邮箱检查（仓库治理：防真实个人邮箱再次进历史）。

背景：历史上有 8 条提交作者邮箱是真实 Gmail（moon279 <wkai42822@gmail.com>）。
.gitkeep 同期的 .mailmap 只改显示；这里在 CI 拦「新提交再带个人邮箱」。

用法：
    python3 scripts/check-commit-identities.py            # 检查 GITHUB_EVENT_PATH
    python3 scripts/check-commit-identities.py --local    # 检查本地 HEAD~5..HEAD

放行白名单（组织规范）：
    - *users.noreply.github.com（GitHub 提供的匿名邮箱）
    - noreply@github.com / actions@github.com（平台系统身份）
    - 含 [bot] 的机器人身份
    - @emubox.local（仓库内假身份）
命中个人邮箱域（gmail/qq/163 等）直接失败。
"""
from __future__ import annotations

import json
import re
import subprocess
import sys

ALLOW_SUFFIXES = (
    "users.noreply.github.com",
    "noreply@github.com",
    "actions@github.com",
    "emubox.local",
)
PERSONAL_DOMAINS = (
    "gmail.com", "googlemail.com", "qq.com", "foxmail.com",
    "163.com", "126.com", "yeah.net", "sina.com", "sohu.com",
    "outlook.com", "hotmail.com", "live.com", "yahoo.com", "yahoo.co.jp",
    "icloud.com", "me.com", "protonmail.com", "proton.me",
)


def is_personal(email: str) -> bool:
    e = email.strip().lower()
    if not e:
        return False
    if any(e.endswith("@" + s) for s in ALLOW_SUFFIXES) or "[bot]" in e:
        return False
    return any(e.endswith("@" + d) for d in PERSONAL_DOMAINS)


def collect_from_event(path: str) -> set[str]:
    with open(path, encoding="utf-8") as f:
        event = json.load(f)
    emails: set[str] = set()
    for c in event.get("commits") or []:
        for role in ("author", "committer"):
            emails.add((c.get(role) or {}).get("email", ""))
    pr = event.get("pull_request") or {}
    for role in ("user",):
        emails.add((pr.get(role) or {}).get("email") or "")
    return {e for e in emails if e}


def collect_local() -> set[str]:
    out = subprocess.run(
        ["git", "log", "-5", "--format=%ae%n%ce"],
        capture_output=True, text=True, check=False
    ).stdout
    return {e.strip() for e in out.splitlines() if e.strip()}


def main() -> int:
    if "--local" in sys.argv:
        emails = collect_local()
    else:
        import os
        event_path = os.environ.get("GITHUB_EVENT_PATH", "")
        emails = collect_from_event(event_path) if event_path else collect_local()

    bad = sorted(e for e in emails if is_personal(e))
    if bad:
        print("✗ 提交身份携带个人邮箱（禁入历史）：")
        for e in bad:
            print(f"    {e}")
        print("请改用 GitHub noreply 邮箱提交：Settings → Emails → Keep my email addresses private")
        return 1
    print(f"✓ 提交身份检查通过（{len(emails)} 个邮箱）")
    for e in sorted(emails):
        print(f"    {e}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
