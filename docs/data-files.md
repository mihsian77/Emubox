# 数据文件说明

仓库根目录的 JSON 按用途分三类。它们由 CI 生成、App 直接拉取，不是构建产物，不要顺手清理。

## App 直接读

| 文件 | 谁读 | 说明 |
| --- | --- | --- |
| `data/emulator-index.json` | App `EmulatorRegistry` | **首屏索引**，约 500KB，全部条目的卡片字段 + `detail_shard` |
| `emulator-details-0..7.json` | App `EmulatorRegistry` | 详情分片，进详情页只拉该条目所在那一片 |
| `data/emulator-ranking.json` | App `EmulatorRegistry` | 榜单与 insights（releases 已剥离，只剩列表字段） |
| `data/news-data.json` | App `NewsRepository` | 新闻，CI 每日两次刷新 |
| `data/driver-registry.json` | App `DriverRegistryRepository` | 驱动源注册表 |
| `app/src/main/assets/source-profiles.json` | App `SourceProfiles` | 驱动/组件源的「给谁用 · 怎么装 · 注意」文案 |

加速节点源清单 `sources.json` 由上游 [EmuHub-APP](https://github.com/Rodrig02005/EmuHub-APP) 维护，不在本仓库。

`app/src/main/assets/emulator-offline.json` 是索引的离线副本（约 500KB），
首启无网时用它出首屏，不再在 Kotlin 里手写内置列表。

**为什么不直接用 `data/emulator-registry.json`**：4MB 出头，其中绝大部分是 `releases`
（每个版本 × 每个资产）。首屏只需要卡片上的二十来个字段，却要先把整包下完。
拆开后首屏流量降到索引大小（-88% 左右）。三份文件必须同步生成，
CI 的 `index-check` 会在 registry 改了但索引没重建时直接失败。

## 全量源（不直接被 App 读）

| 文件 | 谁读 | 说明 |
| --- | --- | --- |
| `data/emulator-registry.json` | 构建脚本 | 全量清单（3.2MB），`build_index.py` 的输入 |
| `data/ranking.json` + `data/ranking-history/` | `scripts/gen_ranking_board.py` | 家族聚合榜，网页榜单源 |
| `data/emulator-retired.json` | 人工 | 已退役模拟器记录（含复核理由） |
| `catalog/source-profiles.json` | `build_source_profiles.py` | 驱动/组件说明的手写文案（可直接改，改完重跑脚本） |

## 审计产物（不入库）

| 文件 | 生成脚本 | 说明 |
| --- | --- | --- |
| `schema-audit.json` | `migrate_schema.py` | 分类体系证据 |

这些文件是核对用的中间结果，跑完看完即可，已在 `.gitignore` 里排除。

## 已删除

- `accelerator-nodes.json`：与 `Accelerator.BUILTIN_NODES` 硬编码内容重复，代码是权威来源
- `icons/resolved.json`：取图流水线的中间产物，`icons/*.png` 本身才是最终产物

## 字段命名约定

一律 snake_case，别名不再接受（`data/emulator-registry.json` / `data/emulator-ranking.json`）：

| 现行 | 已废 |
| --- | --- |
| `logo_url` | `logoUrl` |
| `downloads_total` | `downloads` |
| `latest_tag` / `latest_date` | `latestTag` / `latestDate` |
| `summary` | `desc` |

`summary` 是 README 首段提炼的一句话（没有 README 时用仓库 About，再没有用发布说明），
`description` 保留作者原文。生成脚本：`scripts/fetch_summaries.py`。
校验脚本：`scripts/validate-schema.py`（CI 必过）。

## 字段口径

- `official`：表示该条目自己的官方项目/官方发布仓库，不代表“官方 Winlator”。Winlator 的衍生分支仍为 `false`。
- `source_repo`：发布仓和源码仓分离时的源码仓 `owner/repo`，例如官方 Winlator 的源码仓 `brunodev85/winlator-app`。它和 `repo` 属于同一个项目，审核、评分和去重按同一项目处理，源码仓不单独作为竞品收录。
- `family`：榜单家族聚合键，同项目多个仓库/改版共用一个值，用来把同一项目归到一张卡；不是代码血统字段。缺省时榜单按条目 `id` 单独成组。
- `subcategory`：`windows-compat` 的展示分类（`winlator` / `gamehub` / `bannerhub` / `mobox` / `other-container` / `launcher-tool` / `desktop`），由 `scripts/derive_subcategory.py` 按 id / name / runtime 派生。统计容器方案数量看这一列，不要直接数 `section`。

## windows-compat 收录口径

- 星数只作为社区信号，不作为质量判断或去留的唯一依据。
- 低星、无独立上游改动的 fork 可以按个人备查档收录，标 `needs_review` 或补充证据说明；没有独立改动不等于没用，可能是版本记录、兼容样本或汉化/配置参考。
- 公开主数据（工具箱）和个人备查档的准入标准分开：公开主数据要求来源清楚、条目真实、可定位；个人备查档可放宽到低星和边缘项目。网盘、搬运、破解等红线两条口径都不放松。

## 来源门槛

`validate-schema.py` 会拦两类条目：

1. **网盘/搬运站**：`homepage` / `repo_url` / `download_url` / `latest_apk_url`
   出现 123pan、百度网盘、夸克、蓝奏、9k9k 等域名直接失败。
   这些只是「有人转存了一份」，不构成一手来源。
2. **停更却不写原因**：`dead: true` 必须带 `dead_reason`，否则详情页只剩一个灰名字。

历史上 40 多条只有 123 盘镜像的条目已逐条复核，
目前全库 0 条依赖网盘分发；仍在库里的「无下载」条目都是官方站/Play 分发或纯源码项目。
