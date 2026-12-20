## EmuBox 1.4.1

> **1.4.1 发布快照（2026-12-21）**：模拟器条目 987 · 驱动注册表 135 条 · 资讯 300 · SoC 兼容表 166 · 图标 497 · 作者头像 715 · 配置推荐 63 个 GPU 键（三源）
> **适用设备**：Android 9 及以上，arm64-v8a（64 位）。

这一版是数据与工程质量的收口版本：安装包瘦身、英文界面主路径补完、注册表与配置推荐的数据错误清完、发版后自动同步更新通道。功能面没有大改，但装完会明显感到包更小、数据更新。

### 安装包与数据

- 删掉两份无人引用的过期内嵌数据（`emulator-registry.json` 853 条、`emulator-index.json` 650 条），安装包从 11.3 MB 降到 9.6 MB（这 9.4MB 旧 JSON 在包内压缩后约占 1.6MB）。这两份是 12-01/12-10 的旧快照，App 实际用的是 `data/emulator-index.json` + 离线兜底，它们躺在包里没人读
- 12-20 补收的 18 条模拟器补上一句话摘要（README 16 条 + 仓库 About 2 条），摘要覆盖回到 960+/987
- EmuReady 逐 SoC 兼容报告从 11-09 刷到 12-20（160 → 166 个 SoC），并且挂进每日数据刷新——此前这个脚本没定时，数据停了 6 周没人发现
- 修复索引分片指针：dead 条目（rupeex）不再指向不存在的详情分片

### 驱动注册表

- 修正混装仓库的厂商错配：DroidDeck 拆成 Mali PanVK 与 Xclipse RADV 两条，`mesa-for-android-container` 只收 PanVK，Turnip 不再混进 Mali 区
- `latest_tag` 改按条目 filters 匹配选取，并过滤 amd64/x86_64 构建——`mesa-for-android-container` 之前把 `panvk-…-r1-amd64` 当最新，那包全是 x86；现在指向同版本的 arm64 包
- 校验脚本加固：filters 形态、厂商与架构不得跨系、重复 id 拦截

### 配置推荐（Winlator 社区配置）

- 新增第三源 `bannerhub-game-configs`：19089 份配置 / 3135 个游戏，与 bannerlator 的 upload_token 零重叠；可用样本 14628 份，GPU 键 52 → 63（新增 Xclipse-950、Maleoon-920、Adreno-504/506/508/512/612、Mali-G310/G71、PowerVR-GE8300/GE8322 等）
- 清理跨厂商残留键（`mali_combos` 只留 Mali 键）与版本别名（FEXCore/DXVK/VKD3D/Box64/Turnip 写法归一），并把「社区上传等权样本、非兼容性验证/成功率」的口径写进数据与界面
- 统计层不变的字段：`gpu_combos` / `mali_combos` / `official_recipes` 结构向后兼容；新维度只加字段（`source_counts`）

### 界面与本地化

- 英文界面主路径补完：内容说明类硬编码 185 处清零，芯片名英文化（骁龙→Snapdragon 等）；本轮再清 20 处 if/else 硬编码（重试/不可用/日志折叠/全部厂商/驱动步骤提示等）。驱动实测页与芯片页仍有少量次级文案待译，会在下一批补齐
- 指南页快速选择与设备说明 24 条抽双语资源

### 发版与自动更新

- 打 tag 后自动构建 → 主仓 Release → 同步到 `Emubox-releases` 更新通道（pre+stable 双通道），客户端冷启动即提示更新；不再需要手工跑发布脚本

### 数据快照说明

1.4.0 的 APK 内嵌数据是 12-14 快照（903 条 / 134 驱动）；1.4.1 内嵌 987 条 / 135 驱动 / 1.3.0 配置推荐。数据类改动本来就会随 main 在线生效，本版把内嵌快照也对齐了。
