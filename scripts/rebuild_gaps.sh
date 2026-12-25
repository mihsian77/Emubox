#!/usr/bin/env bash
# 缺口流水线一键重建：验证 → 审计 → 合表 → 出总表/清单
# 用法: bash scripts/rebuild_gaps.sh
set -euo pipefail
cd "$(dirname "$0")/.."

echo "[1/6] validate"
python3 scripts/validate-emulators.py

echo "[2/6] audit (约 90s)"
python3 scripts/audit_registry.py

echo "[3/6] rows"
python3 scripts/build_gap_rows.py

echo "[4/6] board"
python3 scripts/gen_gap_board.py

echo "[5/6] markdown"
python3 scripts/gen_gap_md.py

echo "[6/6] csv"
python3 scripts/gen_gap_report.py
OUT_DIR="${1:-${TMPDIR:-/tmp}/emubox-gaps}"
DATE=$(date +%Y%m%d)
mkdir -p "$OUT_DIR"
mv 缺口清单.csv "$OUT_DIR/项目库缺口清单-${DATE}.csv"
mv 缺口清单.md  "$OUT_DIR/项目库缺口清单-${DATE}.md"
mv 项目库缺口总表.md "$OUT_DIR/项目库缺口总表-${DATE}.md"
mv 项目库缺口总表.html "$OUT_DIR/项目库缺口总表-${DATE}.html"

echo "done: $OUT_DIR"
# 产物默认挪到临时目录（可用第一个参数指定别的目录），仓库根目录不留中间文件
