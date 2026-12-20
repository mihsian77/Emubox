#!/usr/bin/env python3
"""聚合三个 Winlator 社区配置仓库 → app/src/main/assets/winlator-recipes.json

数据源：
  - https://github.com/The412Banner/bannerlator-game-configs  (configs/*.json，components 字段)
  - https://github.com/The412Banner/bannerhub-game-configs    (configs/*.json，settings 里选中的组件)
  - https://github.com/GunaCharanTeja/Winlator-Mali-Community-Configs (configs/*.json，container 字段)

聚合口径：
  按 GPU 型号归组（Adreno-xxx / Mali-Gxxx），统计组件组合出现频率，
  每组输出 TOP3 组合 + 次数 + 占比，供 App 驱动指南「配置推荐」卡展示。
  bannerhub-game-configs 大多数配置把版本写在 settings 的 JSON 字符串里
  （pc_ls_DXVK / pc_ls_VK3k / pc_ls_GPU_DRIVER_ / pc_set_constant_95 等），这里取 displayName。

用法：
  python3 scripts/aggregate-recipes.py [--clone]   # --clone 时先 git clone 三份仓库
"""
import collections
import datetime
import json
import os
import re
import subprocess
import sys
import tempfile
from jsonio import save

BANNER_REPO = "https://github.com/The412Banner/bannerlator-game-configs.git"
HUB_REPO = "https://github.com/The412Banner/bannerhub-game-configs.git"
MALI_REPO = "https://github.com/GunaCharanTeja/Winlator-Mali-Community-Configs.git"
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                   "app", "src", "main", "assets", "winlator-recipes.json")


def norm_gpu(s):
    """GPU 字符串 → 分组键（Adreno-xxx / Mali-Gxxx / Xclipse-xxx / PowerVR-xxx / Maleoon-xxx）。

    旧正则 `(Adreno\\s*TM\\s*)?\\s*(\\d{3,4})|Mali[- ]?(G\\d{2,3})` 不要求 Adreno 前缀，
    任何 3~4 位数字都会被归成 Adreno：Xclipse 940→Adreno-940、PowerVR GE8320→Adreno-8320、
    Maleoon 910→Adreno-910、MT6833GP/SM8250 这类 SoC 名也被算进 Adreno 组（12-19 审计抓到）。
    现在每个厂商都要求自己的字样，SoC 名（无 GPU 关键字）返回 None 不入组。
    """
    if not s:
        return None
    s = str(s)
    m = re.search(r'adreno[^\d]*(\d{3,4})', s, re.I)
    if m:
        return 'Adreno-' + m.group(1)
    m = re.search(r'(?:mali|immortalis)[\s-]*(g\d{1,3}(?:-ultra)?)', s, re.I)
    if m:
        return 'Mali-' + m.group(1).upper()
    m = re.search(r'xclipse\s*(\d{2,4})', s, re.I)
    if m:
        return 'Xclipse-' + m.group(1)
    m = re.search(r'maleoon\s*(\d{2,4})', s, re.I)
    if m:
        return 'Maleoon-' + m.group(1)
    m = re.search(r'powervr.*?(ge\d{4}|bxm[-\w]*)', s, re.I)
    if m:
        return 'PowerVR-' + m.group(1).upper()
    return None


# 组件版本别名归一：只做可判定的前缀/分隔符归一，不合并不同构建变体。
def norm_comp(kind, value):
    v = str(value or '').strip()
    if not v:
        return v
    if kind == 'GPU':
        # turnip-sdk36 / Turnip SDK 36 / Turnip_sdk36 → 同一写法
        if re.match(r'(?i)^turnip[\s_-]*sdk[\s_-]*36$', v):
            return 'turnip-sdk36'
        # Turnip v26.x.y / turnip-26.x.y → Turnip 26.x.y；紧跟 R 序号统一为 -R#
        m = re.match(r'(?i)^turnip[\s_-]*v?(\d+\.\d+\.\d+)(.*)$', v)
        if m:
            rest = m.group(2).strip()
            if re.match(r'(?i)^[-_ ]?r\d+', rest):
                rest = re.sub(r'(?i)^[-_ ]?', '-', rest, count=1)
            return 'Turnip ' + m.group(1) + rest
        return v
    if kind == 'FEXCore':
        # 去掉产品前缀，版本号在前（2508 / 2609-unix 等保持原样）
        v = re.sub(r'(?i)^(?:fexcore|fex)[\s_-]*', '', v)
        return v or str(value)
    if kind in ('DXVK', 'VKD3D', 'Box64'):
        v = re.sub(r'(?i)^' + kind.lower() + r'[-_ ]*', '', v)
        v = re.sub(r'(?i)^v(?=\d)', '', v)
        return v or str(value)
    return v


def _jobj(v):
    """settings 里的组件选择是 JSON 字符串（如 pc_ls_DXVK），解析成 dict 取 displayName。"""
    if isinstance(v, str):
        try:
            return json.loads(v)
        except Exception:
            return {}
    return v if isinstance(v, dict) else {}


def hub_components(d, s):
    """bannerhub 配置 → [(type, name)]：优先 components 字段，否则取 settings 里的组件选择。"""
    cs = d.get('components') or []
    if cs:
        comps = [('GPU' if c.get('type') == '显卡' else c.get('type', ''), c.get('name', ''))
                 for c in cs]
    else:
        comps = []
        dx = _jobj(s.get('pc_ls_DXVK')).get('displayName')
        vk = _jobj(s.get('pc_ls_VK3k')).get('displayName')
        gd = _jobj(s.get('pc_ls_GPU_DRIVER_')).get('displayName')
        fex = _jobj(s.get('pc_set_constant_95')).get('displayName')
        if dx:
            comps.append(('DXVK', dx))
        if vk:
            comps.append(('VKD3D', vk))
        if gd:
            comps.append(('GPU', gd))
        if fex:
            comps.append(('FEXCore', fex))
    comps = [(t, norm_comp(t, n)) for t, n in comps
             if t in ('GPU', 'DXVK', 'VKD3D', 'FEXCore') and n]
    return comps


def walk_json(root):
    for d, _, fs in os.walk(root):
        for f in fs:
            if f.endswith('.json'):
                yield os.path.join(d, f)


def main():
    banner_dir = hub_dir = mali_dir = None
    if '--clone' in sys.argv:
        tmp = tempfile.mkdtemp(prefix='cfg-')
        banner_dir = os.path.join(tmp, 'banner')
        hub_dir = os.path.join(tmp, 'bannerhub')
        mali_dir = os.path.join(tmp, 'mali')
        subprocess.run(['git', 'clone', '--depth', '1', '-q', BANNER_REPO, banner_dir], check=True)
        subprocess.run(['git', 'clone', '--depth', '1', '-q', HUB_REPO, hub_dir], check=True)
        subprocess.run(['git', 'clone', '--depth', '1', '-q', MALI_REPO, mali_dir], check=True)
    else:
        # 无 --clone 时从 /tmp/cfg 读取（CI 外本地调试用）
        banner_dir = os.path.join('/tmp', 'cfg', 'banner', 'configs')
        hub_dir = os.path.join('/tmp', 'cfg', 'bannerhub', 'configs')
        mali_dir = os.path.join('/tmp', 'cfg', 'mali', 'configs')
        banner_dir = banner_dir if os.path.isdir(banner_dir) else None
        hub_dir = hub_dir if os.path.isdir(hub_dir) else None
        mali_dir = mali_dir if os.path.isdir(mali_dir) else None
        if not banner_dir or not hub_dir or not mali_dir:
            print('ERR: 需要 --clone 或 /tmp/cfg 存在（banner/bannerhub/mali）', file=sys.stderr)
            sys.exit(1)

    banner_by_gpu = collections.defaultdict(collections.Counter)
    banner_cnt = collections.Counter()
    bcfg = os.path.join(banner_dir, 'configs') if os.path.isdir(os.path.join(banner_dir, 'configs')) else banner_dir
    for fp in walk_json(bcfg):
        try:
            d = json.load(open(fp))
            gpu = norm_gpu(d.get('meta', {}).get('soc', ''))
            comps = [('GPU' if c.get('type', '') == '显卡' else c.get('type', ''), c.get('name', ''))
                     for c in d.get('components', [])]
            comps = [(t, norm_comp(t, n)) for t, n in comps]
            key = json.dumps(sorted(comps), ensure_ascii=False)
            banner_cnt[gpu] += 1
            if gpu:
                banner_by_gpu[gpu][key] += 1
        except Exception:
            pass

    hub_by_gpu = collections.defaultdict(collections.Counter)
    hub_cnt = collections.Counter()
    hcfg = os.path.join(hub_dir, 'configs') if os.path.isdir(os.path.join(hub_dir, 'configs')) else hub_dir
    for fp in walk_json(hcfg):
        try:
            d = json.load(open(fp))
            gpu = norm_gpu(d.get('meta', {}).get('soc', ''))
            comps = hub_components(d, d.get('settings', {}) or {})
            if not gpu or not comps:
                continue
            key = json.dumps(sorted(comps), ensure_ascii=False)
            hub_cnt[gpu] += 1
            hub_by_gpu[gpu][key] += 1
        except Exception:
            pass

    mali_by_gpu = collections.defaultdict(collections.Counter)
    mali_cnt = collections.Counter()
    mcfg = os.path.join(mali_dir, 'configs') if os.path.isdir(os.path.join(mali_dir, 'configs')) else mali_dir
    for fp in walk_json(mcfg):
        try:
            d = json.load(open(fp))
            dev = d.get('meta', {}).get('device', {})
            gpu = norm_gpu(dev.get('gpu', '') if isinstance(dev, dict) else '')
            c = d.get('container', {})
            comps = [('Wine', c.get('wineVersion', '')), ('DxWrapper', c.get('dxwrapper', '')),
                     ('Box64', norm_comp('Box64', c.get('box64Version', ''))),
                     ('FEX', norm_comp('FEXCore', c.get('fexcoreVersion', ''))),
                     ('Driver', c.get('graphicsDriver', ''))]
            comps = [x for x in comps if x[1]]
            key = json.dumps(sorted(comps), ensure_ascii=False)
            if gpu and gpu.startswith('Mali-'):
                mali_cnt[gpu] += 1
                mali_by_gpu[gpu][key] += 1
        except Exception:
            pass

    def top3(c):
        return [{'combo': json.loads(k), 'count': v,
                 'share': round(v / sum(c.values()) * 100, 1)} for k, v in c.most_common(3)]

    # gpu_combos：bannerlator + bannerhub 合并（两份 upload_token 零重叠，按样本等权累加）
    gpu_by_gpu = collections.defaultdict(collections.Counter)
    gpu_cnt = collections.Counter()
    for src_by, src_cnt in ((banner_by_gpu, banner_cnt), (hub_by_gpu, hub_cnt)):
        for g, c in src_by.items():
            gpu_by_gpu[g].update(c)
            gpu_cnt[g] += src_cnt[g]

    out = {
        "version": "1.3.0",
        "updated_at": datetime.datetime.now().strftime('%Y-%m-%dT00:00:00Z'),
        "description": "Winlator 社区配置推荐（统计层：聚合 bannerlator-game-configs + bannerhub-game-configs + Winlator-Mali-Community-Configs，按社区上传样本等权计数，非兼容性验证/成功率；官方层：入门配置指引）",
        "generated": True,
        "source_counts": {
            "bannerlator-game-configs": int(sum(banner_cnt.values())),
            "bannerhub-game-configs": int(sum(hub_cnt.values())),
            "Winlator-Mali-Community-Configs": int(sum(mali_cnt.values())),
        },
        "gpu_combos": {g: {'configs': gpu_cnt[g], 'top': top3(c)}
                       for g, c in sorted(gpu_by_gpu.items(), key=lambda x: -sum(x[1].values()))},
        "mali_combos": {g: {'configs': mali_cnt[g], 'top': top3(c)}
                        for g, c in sorted(mali_by_gpu.items(), key=lambda x: -sum(x[1].values()))},
    }
    # 官方层：从 data/emulator-ranking.json 同步入门配置（Adreno/Mali 各一条）
    try:
        er = json.load(open(os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                                         'data/emulator-ranking.json')))
        recipes = er.get('recipes', [])
        if recipes:
            out['official_recipes'] = recipes
    except Exception as e:
        print('warn: 未同步 official_recipes', e, file=sys.stderr)
    assert all(k.startswith('Mali-') for k in out['mali_combos']), 'mali_combos 混入非 Mali 键'
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    save(OUT, out)
    print(f'OK  gpu={len(out["gpu_combos"])} mali={len(out["mali_combos"])} -> {OUT}')


if __name__ == '__main__':
    main()
