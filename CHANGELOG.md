# Changelog

版本规则：正式版 `x.y.0`（y = 功能批次，定稿发布）；预发布**不编号**——每个功能批次只对应一条 `vx.y.0-pre` 的 Release，CI 每次构建移动 tag、覆盖 APK、刷新本文件对应段落的正文。本文件每个正式版一节，记录该批全部改动；预发布阶段持续往这一节里追加。

## [1.4.1] - 2026-12-21

### Added
- 配置推荐（winlator-recipes 1.3.0）接入第三源 `bannerhub-game-configs`：19089 份配置 / 3135 个游戏（与 bannerlator 的 upload_token 零重叠），可用样本 14628 份；`gpu_combos` 52 → 63 键（Xclipse-950、Maleoon-920、Adreno-504/506/508/512/612、Mali-G310/G71、PowerVR-GE8300/GE8322 等），新增顶层 `source_counts`；`gpu_combos` / `mali_combos` / `official_recipes` 结构向后兼容
- 发版后自动同步更新通道：`release.yml` 打 tag 构建后自动上传 `app-latest` 资产并写 `Emubox-releases/version.json`（pre/stable 双通道），客户端冷启动即提示更新（依赖 repo secret `RELEASES_TOKEN`）
- EmuReady 逐 SoC 兼容数据纳入每日刷新（`refresh-emuready-soc.py`，此前未挂定时，数据停在 11-09）；11-09 → 12-20，160 → 166 个 SoC

### Changed
- 安装包瘦身：删除两份零引用过期内嵌资产（`assets/emulator-registry.json` 853 条、`emulator-index.json` 650 条，合计 9.4MB），包体 11.3MB → 9.6MB（删掉的旧 JSON 压缩后约占 1.6MB）
- 驱动注册表 `latest_tag` 改为按条目 filters 匹配选取（含原地重建按资产更新时间、非预发布优先），并过滤 amd64/x86_64-only 构建；`mesa-for-android-container` 的 latest 从 `panvk-…-r1-amd64` 回到 arm64 的 `panvk-…-r1`
- 混装驱动仓库拆条并加严过滤：`droiddeck-nonadreno` 保留为 Mali PanVK（strict PanVK），新增 `droiddeck-radv-xclipse`（xclipse/rdna/radv，latest `radv-xclipse-1.9.0-test`）；`mesa-for-android-container` filters 由数组改为对象并 strict 收 panvk；驱动注册表 134 → 135 条
- 配置聚合清理跨厂商键（`mali_combos` 只留 Mali 键，剔除 12 个 Adreno/Xclipse/PowerVR 残留键）与版本别名（FEXCore/DXVK/VKD3D/Box64/Turnip 写法归一，保留 unix/PPA/gplasync 等构建变体）；口径文案改为「社区上传等权样本、非兼容性验证/成功率」，界面改「样本占比 / uploads share」
- 英文界面：内容说明类硬编码 185 处清零（D-87）+ 指南页 24 条（#35）+ if/else 硬编码 20 处（#36 部分），新增双语词条 18×2；芯片名英文化（SocResolver.socEnglishName：骁龙→Snapdragon、天玑→Dimensity 等 18 条）。驱动实测页与芯片页仍留约 100+ 条次级文案待译
- 12-20 补收 18 条模拟器补一句话摘要（README 16 + About 2），摘要空白 27 → 9（官网无仓条目）

### Fixed
- 索引分片指针：无 detail 字段的条目（rupeex）不再指向不存在的分片，`build_index` 写 `detail_shard=-1`
- 校验加固：`validate-registry` 拦 filters 非对象、strict_filter 非布尔、厂商/架构跨系、重复 id；`aggregate-recipes` 断言 `mali_combos` 不得混非 Mali 键
- 外部审计修复（D-86）：8 条驱动源 repo 去 owner 前缀、panvk-jm-kirin 补 /releases 与厂商归一、maturity/gpu_arch 词表归一、删重复条 zfitness-driverscope-web、summary 补 625 条、norm_gpu 厂商前缀必填

## [1.4.0] - 2026-12-14

### Added
- 设备页新增「可玩库」子分区：按本机芯片 GPU 参考分（极客湾手机芯片 GPU 排行，骁龙 865 = 100）与物理内存，把 15 个平台分成「流畅 / 勉强 / 吃力」三档。顶部一条分布条给出整体比例和一句结论（「15 个平台跑得动，Nintendo Switch 差 111 分」）；每行收起时是「本机分 / 门槛 + 能力说明 + 一条按门槛填充的进度条」（刻度线即达标线，远超门槛与刚好过线一眼可分），点开补上流畅线 / 能玩线、同芯片社区报告与推荐模拟器，并可直接跳到库里该平台的项目。差一口气时页面末尾给一张「装 Turnip / PanVK 驱动」的卡片。分数优先用极客湾实测，缺的借同族变体，再按安兔兔 GPU 分保序回归折算（乘 0.85 保守系数，界面显示「≈」）；电视盒子与老款芯片共几十颗没有分数，如实标「无参考分」而不是猜
- 资讯合并为一级分区：设备 / 组件 / 运行库 / 模拟器四处的「资讯」子分区全部撤掉，合成底部第 6 个入口「资讯」。同一份 `data/news-data.json` 原来被四个页面各加载一次、按 `category` 切成四段，255 条里 driver 类 44 条一条入口都没有。新页面按分类 chips（全部 255 / 模拟器 58 / 驱动组件 44 / 组件 54 / 设备 50 / 科技 49）分，选中分类后再出类型 chips（faux123 Turnip / Wine / Proton…），列表按自然日分组、支持标题/摘要/类型/标签搜索
- 支撑类分区互相跳转：驱动 / 组件 / 运行库三页标题下各加一行「相关分区」，直接跳到另外两栏。排查时人常常站在错的页面——在运行库列表里翻 DXVK，其实它在组件区
- 设置页删掉「资源目录地址」输入框：它管的 10 个 turnip + 3 个高通源已全部被 61 条驱动注册表按 `apiUrl` 覆盖，唯一还生效的只剩组件清单地址；留着只会让人以为能换数据源
- 下载库按项目分组：同一 GitHub 仓库的多版本、多文件合成一张卡（`EmuBox v1.4.0-pre` / `Adreno-Tools-Drivers v26.2` / `AdrenoToolsDrivers v25.1`），组头显示文件数、总体积、版本数与最近下载时间，多文件组默认收起、单文件组直接展开。原来 8 个文件就是 8 张同规格大卡，一眼看不出哪些是同一次下载的产物。项目归属从下载 URL 解析（owner / repo / tag），1.4.0 之前的记录没有 URL，按下载目录分类兜底，不按文件名猜
- 驱动区首屏改为「本机推荐」前置：设备摘要 + 匹配到的 3 个驱动 + 可直接下载的文件，放在搜索框之上；原来首屏是 7 个仓库谱系标签 + 折叠的源列表，用户第一句话「我这台该装哪个」在这里得不到回答（推荐卡只存在于设备页）。切到 Turnip / 动态等子分区时推荐卡自动让位，不影响找具体源
- 推荐项文件折叠：三个推荐各摊两版、每版三个文件，加起来近 900dp，搜索框和源列表全被挤到首屏之外。改为默认只露最新版的第一个文件 + 「共 N 个文件 · 展开」，点开展开旧版本与其余文件
- 详情页「发布文件」清单：进页面第一屏就回答「这版到底给了什么」——共几个文件、手机能不能直接装、安卓包/桌面包/源码各几个。以前要翻到最底下的版本卡再展开才看得到文件名，「给了桌面包没有安卓包」这类误导只能靠用户自己发现。`artifacts` / `android_ready` 字段从主库下沉到 index 与离线副本（此前 354 条只在主库里有，App 侧一条都读不到）
- 产物数字口径修正：`artifacts.total` 原先把 sha256sums、.sig 等校验文件也算进去，354 条里 131 条「共 N 个」和明细对不上（Termux 共 48、装包 40）。界面改用归好类的数量，并新增「发布页 N 个文件都不是手机安装包」一档文案
- 版本资产可读性：日志默认折叠 4 行（原来固定 200dp 内嵌滚动，在弹窗整体滚动里几乎拖不动，还把资产列表推到屏幕外）；资产行补架构标签（arm64 / armv7 / x64 / x86 / 通用），文件名被截断时也能选对包；过滤 sha256sums、.sig、.zsync 等校验文件，数量与列表统一口径
- 首屏拆包：`data/emulator-index.json`（374KB，卡片字段）+ `emulator-details-0..7.json`（详情分片），首屏流量 3269KB → 374KB（-89%）。进详情页只拉该条目所在那一片，不再整包等 3MB
- 项目简介贴近官方：`scripts/fetch_summaries.py` 从 README 首段提炼一句话（无 README 用仓库 About，再没有用发布说明），302 条里 294 条有摘要（readme 261 / about 30 / release 3）。卡片和详情页优先展示 `summary`，`description` 保留作者原文
- 模拟器页三级筛选：一级用途分区（主机模拟 223 / Windows 兼容 50 / 原生移植 46 / 前端工具 32 / 视觉小说 3），二级平台家族（任天堂系 / 索尼系 / 复古电脑 / 世嘉系 / 街机与掌机 / PC 与移动端 / 微软系 / 老移动系统），三级具体机型。原来是「分区 + 平台」两级、平台按条数只取前 18，第 19 名之后（atari-2600、colecovision、pico-8…）没有入口；现在进了家族就全列
- `platform_families` 字段：65 种平台取值收敛成 8 个硬件谱系，由 `scripts/derive_platform_families.py` 从 `platforms` 派生（不手填），新增条目自动落位。`multi`（多合一）、`terminal`（宿主）、`visual-novel` / `adventure`（题材）不入家族——它们不是「哪台机器」
- 跨家族条目的机型隔离：一条同时支持 Dreamcast 与 GB 的项目会落进世嘉系和任天堂系，机型行按家族白名单过滤，避免「世嘉系」下面冒出 GB、「微软系」下面冒出 PS3。家族白名单在 Kotlin 与 Python 各存一份，测试比对一致
- 字段命名统一为 snake_case（`logo_url` / `downloads_total` / `latest_tag` / `summary`），新增 `scripts/validate-schema.py` 上 CI，别名出现即失败
- 图标全量入库：113 张自托管到 `icons/<id>.png`（仓库内 58 + APK 内 70），剔除单色填充/空壳/灰圆/宣传图 15 张，其余 160 条走字母牌（另有 29 条社区/官网图标）；另压 144px WebP 进 APK assets（409KB），本地优先、远程兜底
- 新闻系统 v3：Wine 小版本接入（dl.winehq.org 目录源，补齐 10.19–11.20 中间版本）；组件/运行库分类口径统一（Wine / Box64 / Proton-GE 归组件，DXVK / VKD3D-Proton / Wine Mono / Wine Gecko / Mono 归运行库）；IT 之家正文抓取落库；同 url 去重防重复收录
- 新闻卡片弹窗化：卡片去除来源名，点击后应用内弹窗阅读全文（正文优先，无正文回退摘要）；官方条目支持翻译与查看原文
- 各分区新闻列表分页：3 条预览 + 「查看全部」近全屏列表（8 条/页）
- 驱动专区更新动态栏：release 标题 + 日志弹窗，英文自动翻译 + 查看原文
- EmuReady 深度接入：设备页兼容评分卡（品牌+型号 → 社区兼容得分）、模拟器详情弹窗社区报告入口、多关键词 + socName 兜底识别
- 平台标注：桌面模拟器在安卓端装不了，卡片标「仅桌面 · Windows/macOS/Linux」，多生态保留但不假装能装
- 图标补全流水线 `scripts/fetch_icons.py`：按各项目公开仓库的约定路径探测图标 + 人工复核对照表，口径见 `docs/icons.md`
- 模拟器注册表治理：多平台源（GitLab / Gitea / NotABug / Gitee）release 拉取、图标补全、APK 直链修正、来源合规分级与失效标记、release 日志补录、123 盘直达卡片（网盘来源/路径/提取码/打开）
- 注册表扩到 354 条：新增 Termux:X11（X11 图形服务端，nightly APK）与 XinputBridge（Termux-X11 下手柄映射 XInput，含 APK + winefiles）；MiceWine 从主机模拟改归 Windows 兼容层。工具类按「有没有安卓安装包」判收——InputBridge 产物只有 PC 平台（AppImage/Flatpak/tar.gz），未收
- 校验脚本口径修正：`distribution=android-archive` 的 zip 安卓包不再按扩展名判死；`hosts` 白名单补 switch2 / ps4（izpsx 跑 Switch 2、emufive 跑越狱 PS4，是真实宿主）；`artifacts` / `android_ready` / `companion` / `platform_families` 登记进 schema
- wrapper 区：翻译重做（专名与社区术语保留原文，只译解释句）+ 译文/原文切换
- 驱动检测支持驱动包依赖闭包：跨机型高通包的 `libgsl.so` / `libllvm-glnext.so` 按驱动自身目录解析，缺库时直接报出库名，不再是一句 `dlopen failed`
- 崩溃兜底与反馈日志附带：App 闪退时自动落盘崩溃日志（crash-*.log，含堆栈与机型）；反馈表单新增「附带最近日志」开关（默认关），报障时一键带上崩溃记录或驱动实测输出
- 驱动渲染实测开放给 adrenotools 包：Turnip / PanVK 等第三方驱动此前被「不能直载」整类挡死、完全无法实测；现在走注入兼容实测（FPS / 显存回读 / 拷贝带宽），厂商系统驱动仍如实拒测（无 root 环境测不了）

- 分区页重排：设备 / 驱动 / 运行库 / 模拟器 / 组件全部改为「页内子分区」——顶部一条切换条，一次只渲染一个分区。原来所有模块竖排成一条长列表，资讯被压到最底部，看最后一块内容要滑 6~8 屏
- 资讯入口演变：这一版先把资讯从页尾折叠条提成各分区子入口（设备 / 运行库 / 组件 / 模拟器），随后发现四处各揣一份、driver 类完全无入口，于是合并成一级分区，各分区的资讯子入口已全部撤除
- 设备页顶栏恢复指南图标（原来被挪进底部操作条，和「前往驱动专区」挤在一起）；底部只留一个主按钮
- 新闻详情支持封面图；设备/泛科技分区去掉「翻译」「查看原文」按钮（中文原生内容不需要）
- EmuReady 离线聚合：新增 `scripts/refresh-emuready-soc.py`，按 SoC 把同芯片前 3 台机型的社区报告并集聚合到 `emuready-soc-compat.json`（160 个 SoC / 143KB）。设备页不再只显示本机那 1~2 个平台，也不再需要点开跳官网
- GPU 算力对照：新增 `gpu_tflops.json`（27 个手机 GPU 的 FP32 算力与带宽），改按物理量与桌面卡做量级对齐，替代原先的「跑分最近邻」
- 驱动日志导出改为直接落盘到 `Download/EmuBox/logs`（或设置里选的目录），不再走系统分享面板
- 全局下载作用域：下载任务不再绑定页面/Activity 生命周期
- 芯片知识卡单一数据源：改为以 `soc_master.json`（389 颗，随每日数据任务刷新）派生，`soc_knowledge.json` 的 58 条人工校对条目按芯片名覆盖。此前只有手写那 58 条能出卡，主表里有、手写里没有的芯片一律「未收录」，同一颗芯片在跑分卡有数据、在知识卡认不出
- 芯片知识卡补时效与口径：新增「2023 年发布 · 旗舰」一行，QCS/QCM 系列标「嵌入式 / 车机版」；来源说明从「公开跑分平台综合整理」改为具体的 socpk 芯片库 + 安兔兔天梯
- 模拟器项目列表：社区下载量名次勋章（前 3 名金银铜，只给进榜的 59 条挂，其余不硬排名次）、平台/家族标签行（Switch 2 · PS2 · Citra 分支）、作者头像兜底
- 新闻列表支持标签筛选：官方组件按类型（Wine / Proton / Turnip），资讯按主题（芯片 / 系统 / 手机 / AI），合并成一排、按条数排序，这就是各标签的分类页入口
- Release 正文按纯文本渲染：清理 `#` / `**` / `[文字](网址)` 等 Markdown 标记，正文内嵌图（GitHub user-attachments）单独展示
- 驱动注册表补到 61 个源：Amaral Adreno Tools、AnkaTurnip、DroidDeck 官方驱动集、MaliSX2、MaxQ 驱动合集、PanVK Kirin 990、PS5 Vulkan（RADV）、Turnip Duo（Adreno 722）、Turnip Enhanced（超级 Turnip）。九条仓库均已核实存在，并同步重新生成 `source-profiles.json` 的适用机型与安装步骤

### Fixed
- 英文模式界面语言泄漏清欠：分区/类别标签、详情弹窗提示、ArtifactKind 标签、下载诊断红条等约 200 处此前硬编码中文、切英文仍原样上屏，全部改走双语资源（英文界面不再漏中文），并加硬编码棘轮闸门防回潮
- EmuReady 兼容卡只显示两个类别：本机报告仅 2 个平台时把同芯片社区聚合的 15 条整体盖掉，且整卡错标「本机实测」；现在本机优先、同芯片报告补缺合并展示（实测 2 行 → 9 平台），逐行标设备级/芯片级来源，混合来源挂「本机实测 + 同芯片参考」徽章
- 详情页空发布区假文案：有直链但非 GitHub release 渠道的条目（Gitea / 官网 CDN / nightly.link / 仓库内直链）下面接一句「暂无发布版本，可在仓库查看」自相矛盾，改为「版本列表未收录此发布渠道，安装包可直接下载」；abyssme 清除过期注记（红字「暂无预编译安装包」与下载按钮并存的假提示）
- 详情页「发布文件」卡与版本卡数字口径统一：头部「共 N 个」改数最新 release 里的可下载资产，与下方版本卡同一过滤器。此前头部用注册表归类数（openMSX 只认出 1 个源码包）、版本卡按文件数出 5 个，同一弹窗两个数字
- 直链下载的文件名不再裸奔：卡片与弹窗的下载按钮优先用注册表里作者上传的原文件名，URL 末段（nightly.link 的构建编号如 `10980418963`）没有扩展名时补 `.apk`，下载完成即可直接点击安装
- 驱动区 4 个「只有源码、一个可下载包都没有」的仓移出注册表：Turnip-Enhanced（mesa 纯源码 fork，0 release / 0 tag）、PS5_Vulkan（只出 Actions 产物、需登录，且是 PS5 硬件驱动，安卓侧装不上）、maxi000q/drivers（空仓）、panvk-mtk（纯源码）。驱动区是按 release 拉文件列表的，这类条目进去只会渲染成红色「没有可用的发布版本」。余下 57 条逐个核过产物
- 模拟器区 8 条源按实测修正：ProsperoEden 仓库与 release 资产双双 404、Torzu 上游转 451（DMCA）进 dead；BananaNative 与 NeXium 迁到自建 GitLab 后改指新址（前者 v0.1.5 → v0.3.14，直链实测可用）；Termux 增强镜像的 `repo_url` 原本错填成官方 `termux/termux-app`；AzaharPlus 的 ★25 空壳 fork（纯源码、Play 链接指向 Lime3DS、15 个月未推）移入 `data/emulator-retired.json`。条目 354 → 353
- 驱动版本号补齐：57 条里 9 条一直没记版本（界面显示空），现已按上游补上；另 9 条上游确实发了新版（Banners-Turnip `20261110`→`20261113-r2`、faux123 五个仓 `1.1.4`→`1.1.6`、RADV Xclipse `1.8.0`→`1.9.0` 等）
- 预发布包号与 versionCode 对齐：`NAME` 取 `GITHUB_RUN_NUMBER`、`CODE` 取 `% 900 + 1`，同一个构建序号在两处不同，导致 `1.4.0-pre.442` 配 `10400443`。改为两处都用同一个 `BUILD`
- 骁龙 855 Plus 被认成骁龙 860：`sm8150-ac` 一条把 855+ 的三种写法和 860 混在别名里，按「命中键最长」取到 860（名字、机型、跑分全是 855+ 的）。按部件号拆成 `sm8150-ab`（855+）与 `sm8150-ac`（860）两条，860 的跑分没有同口径来源，留空而不是抄 855+ 的
- 同一系列两套写法：`曦力 G99` 与 `Helio G96` 并排出现，统一为 Helio，旧写法保留在别名里不影响识别
- 深色模式弱文字发虚：`onSurfaceFaint/Fainter` 提到 4.5:1 以上，散落的 `alpha=0.4~0.8` 文字统一收敛；亮色背景压到 `#E9ECF3`，纯白卡片不再和背景糊成一片
- 下载「一点就自动暂停、必须再点一次」：下载协程原来跑在 `rememberCoroutineScope()`，切分区/列表项回收/Activity 重建都会取消它，取消在传输层等价于暂停。改为全局作用域
- 驱动声明弹窗按钮「点不动、只能重启」：弹窗开关读的是 SharedPreferences，写盘不触发重组，条件恒为真。改为可观察状态，点「稍后」只关本次、不替用户确认
- 运行库资讯恒为空：数据管道只产出 `emulator/device/component/driver/tech` 五类，页面却按 `category == "runtime"` 严格比对。改为按 type 从 component 里拆出 DXVK/VKD3D/Mono/Gecko
- 等效 PC 配置严重失真（8 Gen 2 被算成 RTX 2060 SUPER，实际差 8~10 倍）：手机 GPU 分与桌面 GPU 分不是同一张榜，数值却同量级。删除分数最近邻，改按 FP32/带宽做物理量对照
- 模拟器体验预估凭空判定（8 Gen 2 跑 Winlator 被判「不建议」）：自造安兔兔阈值改为 EmuReady 社区实测分，没有报告就不给结论
- 机翻把品牌名音译错（Ludashi → 「路大师」）：加专名纠错表
- 设备页首屏长时间停在「正在检测硬件」：`isLoading` 原来要等注册表 + 组件清单 + 全部 releases 拉完。改为硬件采集完成即放行，网络部分后台继续
- 12 条桌面/主机构建被写进 `latest_apk_url`（DOSBox-X 的 zip、DOSBox-Staging 的 exe、MeloNX 的 ipa、Ryujinx 的 AppImage），安卓端会给出一个装不上的下载按钮。已移到 `download_url`，并加进 schema 校验
- 离线内置列表与 registry 脱节：Kotlin 里手写 130 条字面量，早已和 registry 不同步（有把 .png 当 APK 的条目、缺 summary）。改为读 `assets/emulator-offline.json`
- `channel` 脏值（`stable/unknown`、`alpha`、`nightly`、`canary`、`archive`）归一为 `stable` / `prerelease`
- 版本号停在旧正式版：刷新脚本优先挑「非预发布」那条，只发 nightly/beta 的项目永远拿不到新版本，发过预发布的项目在按日期排序里也会被排到后面。改为「最新一条就是当前版本」，`channel` 标 `prerelease`，当前版本只有源码包时回退到最近带 APK 的版本
- 图标用作者头像顶替：同一作者多个项目在列表里是同一张脸。改为「真图标 → 首字母字母牌（按名称散列配色）」，作者头像退出链路
- 只有 `download_url`、没有 homepage 的条目按钮变灰（DraStic / MYPS2），按钮回退链补上 `download_url`
- 下载稳定性：416 续传死循环根治、下载完成判定兜底（解决「完成仍卡连接中 / 误报失败」）、死文件记录可删与卡死放行重下、失败原因可视化、捆绑包下载容错与结果汇总重试
- 设备页 Mali/Immortalis GPU 误标为 Adreno（从 renderer 提取厂商型号）
- 驱动检测超时与崩溃状态判定、GPU 跑分数据可信度与 PC 对比口径修正
- 驱动专区仓库图标/简介截断/下载卡连接、来源切换弹窗更新时间内置化
- 新闻管道：驱动资讯不再混入 IT 之家杂项，官方 release 条目优先保留（组件/运行库资讯防空）
- 新闻分类迁移重复收录（历史 component 条目与新抓 runtime 条目同 release 双 id）
- 文件权限失败无任何提示：启动跳系统授权页，用户直接返回后下载全部失败且查不到原因。改为全局提示条 + 返回未授权时说明对话框（去设置 / 改选文件夹 / 稍后三条出路），下载建文件失败时也按缺权限给出指引
- 下载不是前台服务：GB 级驱动切后台或锁屏被系统冻结，回来显示暂停。改为活动下载期间常驻 dataSync 前台服务（含进度通知），下载结束自动停止
- Vulkan 格式矩阵只读 32 位特性位（`vkGetPhysicalDeviceFormatProperties`）：1.3/1.4 的 `VK_FORMAT_FEATURE_2_*` 高位标志被截断，表现为「DXVK 要的特性显示不支持」。改用 `VkFormatProperties2` + `VkFormatProperties3` 采集 64 位值，驱动不支持时明确标注只含 32 位
- GitHub API 未认证限额 60 次/小时，冷启动并发拉多个驱动源会 403 且列表直接变空。加可选 Token（Keystore 加密、经代理自动剥离）+ 限流/无 release 两种空态说明
- DeepSeek Key 明文存 SharedPreferences。改为 Android Keystore AES/GCM 加密存储，旧明文启动时一次性迁移并删除
- FileProvider 暴露整个 `Android/data/<pkg>/files/`。收窄到 `files/Download/` 一层，驱动解压目录与测试中间产物不再可被外部读取
- 芯片知识卡认错芯片：GPU 型号兜底与名称键混在一起按「键最长」取，而 Adreno 650 被 865/865+/870 共用，上报 865 会显示 870。改为名称优先、GPU 只在唯一候选时采用，多义时如实显示未收录
- 升级建议把车机模组当升级目标：主表里混着 QCS8550 / QCM 系列（跑分高于同期手机芯片），候选池未按形态过滤
- 模拟器图标一律字母牌：作者头像被从链路里移除后，绝大多数没有 social preview 的仓库都退化成首字母方块，列表辨识度反而下降。恢复「真图标 → 作者头像 → 字母牌」
- 第三方驱动加载前无风险告知：首次进驱动/组件分区说明「驱动是原生代码，只装可信来源」
- 加速节点拼接保留 `http://` 前缀的原始 URL，拼出 `https://proxy/http://github.com/…` 必然 404。改为统一规范化为 https
- 原生移植项目只有英文原名，中文用户看不出是哪个游戏：注册表新增 `name_zh` 列，33 条移植项目逐个核对作品名后补上（《塞尔达传说 时之笛》《班卓熊大冒险》《银河战士 Prime》…），卡片与详情页在原名下方显示
- Switch 2 平台认不出来：`infer.py` 补 `switch2` 规则（且 switch2 ⊂ switch），注册表里 8 条与 Switch 2 相关的条目（Eden 系四个分支、Eglantine、Lichii、NX2Apple、NSP Box）此前有 4 条只标了 `switch`，按「Switch 2」筛只剩一条打包工具；平台中文名同步补 `Switch 2`，不再直接显示原始 key
- 社区推荐英雄卡只写名称和星标，看不出推荐理由：改成「299 个项目里热度第 1 · 3 天前更新 · 有 Android 直装包」这类只用数据能核对的依据
- 卡片上的红字说明被截成两行且详情页不展示：详情页补完整说明块，长内容不再丢
- 升级建议候选池从 28 条手写别名换成 `soc_master.json` 全表（389 颗带跑分），并按国内厂商重排：先同芯片厂商、再按常见机型里的国产品牌热度（小米/红米/华为/荣耀/vivo/iQOO/OPPO/一加/真我…）、最后才比增益；每档补「常见机型」，Exynos / Tensor 这类国内无行货的只可能出现在次选
- GPU 跑分并入「实测」的驱动实测卡：选驱动 → 出图 + 图案断言 + 填充/拷贝带宽 + 计算吞吐 + 综合分一次跑完，结果跟着这份驱动走。原来「渲染实测 / 驱动检测 / GPU 跑分」三个入口各自跑一遍，用户不知道点哪个
- 详情页「发布文件」与下载按钮自相矛盾（17 条）：最新版只发源码/桌面包时，按钮回退到更早那个带 APK 的版本，说明块却写「手机装不了 · 只有桌面端或源码」，旁边就挂着能装的包。改为同一口径，直接说「最新版没有安卓包 · 下载按钮给的是 `RELEASE_0_15_0`」；发布页没有附件、包走 nightly.link 或作者 CDN 的条目，不再写「作者没把安装包传到发布页」，弹窗底栏同时补一个「下载」主按钮——这类条目原来一个可点的文件都没有，只能退出去再点卡片
- 下载包版本归属记错（17 条）：`latest_apk_tag` 是手工补的，和 URL 对不上——EmuCoreX 的按钮明明指向 `v0.6.0`，界面却提示「不是最新的 v0.6.0」。改为按 URL 反查该资产所属 release，索引生成时重算，刷新脚本写库时同步落这一栏
- 入库正文截断口径统一：同一个 `latest_body` 在三处分别按 500 / 1500 / 2000 字符切，且按字符硬切会把 `<a href="…` 切成半截，留下没有闭合 `>` 的残行，任何标签正则都剥不掉，App 里就显示半截地址。抽 `scripts/common.py:clip_body` 统一处理（按行截断、避开未闭合标签），历史数据按同一口径重洗 24 处
- 模拟器注册表校验恢复通过：`afeimod/linbox` 11-16 还在发新版，却留在「已确认下架」清单里（当日 GitHub 404 属误判）；`citron-neo/ci` 已转 451 反而漏登记。清单按当前状态修正，并给 linbox 补上说明——它只发 Wine 前缀模板包，不是手机安装包

### Changed
- 模拟器专区：分类折叠改为合并大分类切换（首行大分类，点击查看全列表与其他小分类），减少分类条目占用空间
- Release 列表整理：1.3.0 改回正式版，删除无意义的 1.3.5，正式版命名统一为 EmuHub-CN x.y.z

## [1.3.0] - 2026-10 中旬

### Added
- EmuReady 兼容性数据库接入（设备查询入口）
- 新闻数据管道（IT 之家每日刷新 + 离线兜底）与主页/模拟器资讯 UI
- 驱动更新提示（registry release 字段扩展 + 更新卡/徽标）
- wrapper 区（winlator-contents 清单 + release 区块）
- 设备页 SoC 知识库、跑分引擎（curated 数据 + PC 对比）
- 123 盘监控、bench 数据自动刷新管道
- UI 主题重构（璃光暗夜模板）

### Fixed
- 芯片知识数据准确性（骁龙 8 Gen 2 CPU 规格等）
- SoC 跑分引擎无数据、驱动检测列表过滤

## [1.2.0] - 2026-10 上旬

### Added
- 模拟器专区（t3st31/the412banner 双源合并、分类折叠、图标链路统一）
- 对比矩阵 + 版本 diff + 全局搜索
- 收藏/视图模式/发布时间
- SoC 知识库全量数据、驱动对比矩阵、下载库信息补全
- 数据源扩展（趋势/食谱/统计）与 Insights UI

### Fixed
- 模拟器专区深度修复（fork 条目恢复、空 windows 分类清理、下载缺失补齐）

## [1.1.0] - 2026-09 底

### Added
- 驱动专区（data/driver-registry.json 注册表 + 自动匹配引擎 + meta.json 解析）
- 组件专区（catalog 双源合并 + 来源排序 + 捆绑包）
- 运行库专区（官方直链层 + URL 替换表 + 免责声明）
- MirrorHub 加速层（多节点测速/自动选择/Code Search 发现）
- 驱动检测与自定义驱动加载（native Vulkan 采集 + AdrenoTools 集成）
- GPU/CPU 跑分（native 基准）

### Fixed
- 下载机制（断点续传/自动重试/多线程/416）
- 下载路径分类子文件夹 + 自定义目录

## [1.0.0] - 2026-09 中旬

### Added
- 包名迁移 com.emuhub.cn → com.emubox.app
- 应用名与图标替换、README 独立化
- 底部 5 Tab 导航重构、AGP/CMake/NDK 工程骨架
