# 图标策略

## 当前链路

- 条目字段 `logo_url` 存自托管的 jsDelivr 图标地址、GitHub 作者头像地址，或留空。
- App 优先使用本地资源：`icon-manifest.json` 覆盖的条目从 `assets/icons/<id>.webp` 读取；没有项目图标时，若 `logo_url` 为空或指向 GitHub 头像，会尝试 `assets/avatars/<owner>.webp` 本地头像，再退到在线 GitHub 头像。
- 在线头像加载失败或没有 owner 时显示首字母圆形牌，不会留空白。
- 网页端直接使用 `logo_url`，空值由页面按名称显示首字母牌。

## 取图优先级

1. **APK 里的 launcher 图标** —— 用户装完看到的就是它，唯一「所见即所得」的来源
2. **仓库里的 `fastlane/metadata/android/<locale>/images/icon.png`** —— F-Droid 规范，512×512
3. **仓库里的 `res/mipmap-*/ic_launcher.png`** —— 取最高密度
4. 官网 `apple-touch-icon` / `og:image` —— 只对桌面项目兜底，命中率低且尺寸不齐
5. **字母牌（首字母 + 按名称散列的品牌色）** —— 明确表示「没有官方图标」，不做假

宁可撤掉也不用错图：榜单站给整个家族共用一张图、宣传插画当方形图标、商店截图带角标或版本标识，这类与条目所指不符的图都不保留。

作者头像只作为没有项目图标时的兜底显示，不算项目图标；打包进 App 的本地头像用于避免国内网络拉不到 GitHub 头像。头像兜底保留，不改成只走字母牌；在线头像也失败时仍显示首字母牌。

## 两条自动化路径

`scripts/fetch_icons.py` 已实现，两种模式互补，都支持 `--ids` 指定条目：

| 模式 | 做法 | 覆盖 |
| --- | --- | --- |
| `--probe` | 按约定路径 HEAD jsDelivr | 开源安卓工程，mipmap 为主，fastlane 次之 |
| `--apk` | Range 读 zip 尾部目录 + 只拉图标本体 | 有 APK 直链的条目 |

APK 路径的关键点：不下载整包。zip 的中央目录在文件末尾，先取末尾一段定位 `PK\x01\x02`，再对目标条目发一次 Range 请求，deflate 解压即可。
混淆包（资源名被改成 `res/as.png`）按体积 + 正方形 + 尺寸区间猜。

**但 APK 路径不能全自动**：部分条目会抽错（抽到手柄贴图、白色自适应前景、白底白字图标等）。流程必须是「机器抽 → `--sheet` 拼对照表 → 人眼过一遍 → 不合格的删掉」。`--probe` 和 `--apk` 都不会自动改 registry 的 `logo_url`，确认后需手动写回并重建资源。

给空 `logo_url` 的 active 条目补图时，先用 `--apk-missing` 抽到 `icons/_staging/`（只写暂存区、不碰 registry），再用 `--sheet-staging` 拼对照表人工过目，确认后才写入 `icons/` 和来源记录。

## 统一后处理

- 目标画布 512×512，居中，留 8% 安全边（安卓自适应图标会被裁圆角）；历史图标尺寸尚未统一。
- 透明底转白底：白底白字的 logo 在深色卡片上会消失。
- 输出 PNG 放 `icons/<id>.png`，registry 的 `logo_url` 指向
  `https://cdn.jsdelivr.net/gh/mihsian77/Emubox@main/icons/<id>.png`
- 本地资源由 `scripts/build_icon_assets.py` 生成（144px WebP 与 `icon-manifest.json`），改完图标后需要运行。

## 来源记录

`icons/resolved.json` 与 `icons/*.png` 一一对应，记录每张图标的来源字段：

| 字段 | 含义 |
| --- | --- |
| `via` | `play` 商店页 / `repo` 仓库文件 / `apk` 发布包提取 / `avatar` 作者头像 / `site` 官网图标 / `store` 官方商店图标 / `ranking-site` 徽标站转存 / `legacy` 早期批量导入无法定位单张地址 |
| `path` | 已知的仓库内路径或官网文件名 |
| `batch` | 批量补录或抓取对应的提交短哈希（`legacy` 批次用来追溯当时的提交说明） |
| `note` | 来源补充说明；`legacy` 条目用它写明当时批次包含哪些来源类型 |

`--probe`、`--apk` 和后续人工补图都应同步写入对应条目。早期批量导入的图标没有逐张留档，已归入 `legacy` 并保留批次说明，不补造一手地址。

## 质量检查

`python3 scripts/check-icon-quality.py` 检查 `icons/` 与 `icons/resolved.json` 的对应关系：缺来源或来源指向不存在的 PNG 时失败退出；低清图、重复哈希、legacy 来源、空 `logo_url` 与尺寸分布作为提示输出，支持 `--json`。CI 的 `icon-check` job 会在改动图标、来源记录或检查脚本时运行结构校验。

## 已知限制 / 待改进

- 早期批量导入的图标只有批次级记录，无法确认单张图标的一手地址。
- 作者头像仍是部分条目的兜底来源；个别作者 GitHub 账号已注销时保留原头像尺寸，不再强行放大。
- `logo_source` 字段语义与实际链路不一致，多数条目为空。
- 新条目入库后自动跑一次 `--probe` 目前靠手动，未接自动触发。