#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""对仓库根目录 feedback.json 生成 Ed25519 分离签名，并同步 App 内置配置。

私钥来源：环境变量 FEEDBACK_DATA_SIGNING_KEY（PKCS8 PEM），仅存放在 CI secret，
不写进仓库或安装包。签名对象是 feedback.json 的原始字节。

用法：
    FEEDBACK_DATA_SIGNING_KEY="$(cat key.pem)" python3 scripts/sign_feedback_config.py
"""
import base64
import json
import os
import sys
from urllib.parse import urlsplit

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CONFIG = os.path.join(ROOT, "feedback.json")
SIG = os.path.join(ROOT, "feedback.sig")
ASSET_CONFIG = os.path.join(ROOT, "app", "src", "main", "assets", "feedback.json")


def validate_config(doc):
    urls = doc.get("relay_urls") if isinstance(doc, dict) else None
    if not isinstance(urls, list) or len(urls) > 5:
        sys.exit("拒绝签名 feedback.json：relay_urls 必须是最多 5 个地址的列表")
    for u in urls:
        if not isinstance(u, str) or len(u) > 300 or not u.startswith("https://"):
            sys.exit("拒绝签名 feedback.json：relay_urls 只允许 https 地址（≤300 字）")
        parsed = urlsplit(u)
        if (not parsed.hostname or parsed.username is not None or parsed.password is not None
                or parsed.query or parsed.fragment):
            sys.exit("拒绝签名 feedback.json：地址不能带账号、查询串或锚点")


def main():
    pem = os.environ.get("FEEDBACK_DATA_SIGNING_KEY", "")
    if not pem.strip():
        sys.exit("缺少 FEEDBACK_DATA_SIGNING_KEY 环境变量（Ed25519 私钥 PEM）")
    try:
        from cryptography.hazmat.primitives import serialization
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
    except ImportError:
        sys.exit("需要 cryptography：pip install cryptography")
    try:
        key = serialization.load_pem_private_key(pem.encode(), password=None)
    except Exception as e:
        sys.exit(f"FEEDBACK_DATA_SIGNING_KEY 解析失败: {e}")
    if not isinstance(key, Ed25519PrivateKey):
        sys.exit("FEEDBACK_DATA_SIGNING_KEY 不是 Ed25519 私钥")

    try:
        raw = open(CONFIG, "rb").read()
        doc = json.loads(raw)
    except Exception as e:
        sys.exit(f"feedback.json 读取或解析失败: {e}")
    validate_config(doc)

    sig = key.sign(raw)
    with open(SIG, "w", encoding="utf-8", newline="\n") as f:
        f.write(base64.b64encode(sig).decode() + "\n")
    with open(ASSET_CONFIG, "wb") as f:
        f.write(raw)
    print(f"feedback.sig 已生成（配置 {len(raw)} 字节，中继 {len(doc['relay_urls'])} 个）")


if __name__ == "__main__":
    main()