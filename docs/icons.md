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

作者头像只作为没有项目图标时的兜底显示，不算项目图标；打包进 App 的本地头像用于避免国内网络拉不到 GitHub 头像。后续是否完全去掉头像兜底改走字母牌，待单独确认后再改。

## 两条自动化路径

`scripts/fetch_icons.py` 已实现，两种模式互补，都支持 `--ids` 指定条目：

| 模式 | 做法 | 覆盖 |
| --- | --- | --- |
| `--probe` | 按约定路径 HEAD jsDelivr | 开源安卓工程，mipmap 为主，fastlane 次之 |
| `--apk` | Range 读 zip 尾部目录 + 只拉图标本体 | 有 APK 直链的条目 |

APK 路径的关键点：不下载整包。zip 的中央目录在文件末尾，先取末尾一段定位 `PK\x01\x02`，再对目标条目发一次 Range 请求，deflate 解压即可。
混淆包（资源名被改成 `res/as.png`）按体积 + 正方形 + 尺寸区间猜。

**但 APK 路径不能全自动**：部分条目会抽错（抽到手柄贴图、白色自适应前景、白底白字图标等）。流程必须是「机器抽 → `--sheet` 拼对照表 → 人眼过一遍 → 不合格的删掉」。`--probe` 和 `--apk` 都不会自动改 registry 的 `logo_url`，确认后需手动写回并重建资源。

## 统一后处理

- 目标画布 512×512，居中，留 8% 安全边（安卓自适应图标会被裁圆角）；历史图标尺寸尚未统一。
- 透明底转白底：白底白字的 logo 在深色卡片上会消失。
- 输出 PNG 放 `icons/<id>.png`，registry 的 `logo_url` 指向
  `https://cdn.jsdelivr.net/gh/mihsian77/Emubox@main/icons/<id>.png`
- 本地资源由 `scripts/build_icon_assets.py` 生成（144px WebP 与 `icon-manifest.json`），改完图标后需要运行。

## 已知限制 / 待改进

- `icons/resolved.json` 只记录了部分图标的来源与抓取方式，历史图标缺来源记录；抽查或换图时无法仅凭数据判断出处。
- 图标尺寸不统一，存在小于 128px 的老图，高分屏上偏糊。
- `logo_source` 字段语义与实际链路不一致，多数条目为空。
- 文档与实现曾不一致：早期文档写「头像从链路删掉」，但代码与数据仍保留头像兜底。
- 新条目入库后自动跑一次 `--probe` 目前靠手动，未接自动触发。