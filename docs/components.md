# 组件 / 运行库 / 驱动：三套数据各是什么

> 下表规模以对应数据文件当前内容为准，会随每日刷新变化。

App 里三个分区看着相近，实际是三套互不相干的数据。

| 分区 | 数据从哪来 | 谁在更新 | 条目规模 |
|---|---|---|---|
| **驱动** | `data/driver-registry.json` 登记仓库 + 各仓 GitHub releases | 仓库每天 02:40 | 以 registry 当前条目为准 |
| **组件** | 社区 `contents.json` 清单，App 运行时直连 | 清单维护者发新构建 | 以清单当前版本名为准 |
| **运行库** | `The412Banner/winlator-contents` 的 `components.json` + 若干官方直链 | **人工补录，不自动跟踪** | 以 `components.json` 当前条目为准 |

组件清单来源（`SourceCatalog.kt` 的 `componentSources`）：

| id | 名称 | 清单 |
|---|---|---|
| `winnative` | WinNative-Emu | `WinNative-Emu/Components` 的 `contents.json` |
| `xnick` | Xnick Nightly | `nicholasx417/WinNative-Components` 的 `contents.json` |
| `banner-components` | The412Banner | `The412Banner/winlator-contents` 的 `contents.json` |
| `ref4ik` | REF4IK | `REF4IK/Components-Adrenotools-` 的 `contents.json` |
| `arihany` | Arihany WCP Hub | `Arihany/WinlatorWCPHub` 的 `pack.json` |
| `stevenmxz-wcp` | StevenMXZ WCP | `StevenMXZ/Winlator-Contents` 的 `contents.json` |

## 一、组件的类型

| 类型 | 上游仓库 | 上游最新 | news 是否跟 |
|---|---|---|---|
| DXVK | `doitsujin/dxvk` | v3.1.1 | ✅ release |
| VKD3D | `HansKristian-Work/vkd3d-proton` | v3.1 | ✅ release |
| D7VK | `WinterSnowfall/d7vk` | v2.4 | ✅ release |
| FEXCore | `FEX-Emu/FEX` | FEX-2611 | ✅ release |
| Box64 | `ptitSeb/box64` | v0.4.4 | ✅ release |
| WOWBox64 | `butilly/box64`（同步 ptitSeb） | tag `v0.4.5-1` | ✅ tag |
| Proton | `ValveSoftware/Proton` | proton-11.0-2 | ✅ release |
| | `GloriousEggroll/proton-ge-custom` | GE-Proton11-12 | ✅ release |
| Wine | `dl.winehq.org` 源码目录 | 11.21 | ✅ 目录源 |

附：Wine Mono / Wine Gecko（dl.winehq.org）、Mono（mono-project.com）也算组件区的附加项。各类型在清单里的版本名数量以对应清单当前内容为准。

## 二、分支与构建变体

清单里的版本名带后缀，后缀就是构建口径，同一个上游版本会有多份。

**DXVK 变体**：base（官方 release + 普通 arm64 构建）、gplasync（异步管线编译，降卡顿）、sarek（WinterSnowfall 的 DXVK 分支，面向老 GPU / Mali，额外支持 D3D7/6/5）、arm64ec（Windows-on-ARM 的 ARM64EC 目标，Winlator 系必需）、dyasync（另一条异步构建）。

**panvk 不是 DXVK 的分支**：`isygold/panDXVK` 是独立项目，专适配 Mali 的 PanVK，
在驱动区登记，不要在组件区找。

其他类型也有各自变体：VKD3D（proton / arm64ec / gamesir / tilting）、
Proton（arm64ec / base，含 DroidDeck-Proton、coffincolors 等构建）、
Wine（base / arm64ec-proton）、FEXCore（按月编号，另 nightly / stable）、
D7VK（base / arm64ec / nightly）。各变体数量以清单当前内容为准。

## 三、运行库：全是人工补录，不跟上游

`components.json` 的条目以当前清单为准，provider 以 Microsoft 为主。

- 下载链接指向 `github.com/The412Banner/winlator-contents/releases`（转存镜像）；少量为 `download.microsoft.com`、`download.visualstudio.microsoft.com` 官方域名。
- App 另硬编码若干条官方直链（.NET、VC++、.NET Framework、WMV9、Wine Mono 等），版本号写死，换版本要改代码发版。除 mono 走 `dl.winehq.org`，其余都是 `aka.ms` / `download.microsoft.com`。
- 社区清单的 mono 停在 **10.4.1**，官方层补到 **11.3.0**；gecko 2.47.4 已是最新，不补。
- **mono 必须配 Wine 大版本**：Wine 11.x 用 11.3.0，Wine 9/10 仍用 10.x。不是越新越好。

**结论：运行库不跟上游仓库自动更新。** 全部是清单式人工补录 + 镜像托管，
上游只在"溯源链接"这一层出现（`RuntimeLibrary.kt` 的 `RuntimeSource.lookup`）。

## 四、维护动作

- 组件源缺类型 → 改 `scripts/refresh-news.py` 的 `OFFICIAL_SOURCES`，`type` 必须与本文第一节的类型名逐字一致。
- 组件清单地址变了 → 改 `SourceCatalog.kt` 的 `componentSources`。
- 运行库要换版本 → 改 `winlator-contents` 上游清单，或在 `RuntimeLibraryRepository.kt` 的 `officialEntries` 里加直链。
- 驱动仓登记 → 改 `data/driver-registry.json`。
