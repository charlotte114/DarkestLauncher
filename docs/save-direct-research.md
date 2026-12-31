# 存档直达、单档管理与引擎存档管线逆向笔记

这份笔记记录「从启动器直接进入指定存档位（不经过标题页和存档选择页）」以及「按单个存档位管理存档与 MOD」的逆向依据、内存/磁盘结构和验证方法。面向维护者。

配套参考：
- [逆向方法论与工具链经验](reverse-engineering-methodology.md) —— NSO 解析、重定位、RTTI/lambda 定位、动态探针与 hook 方法、模拟器与自动化验证、并行子 Agent 防 OOM 经验。
- [存档格式、存储设备与移植层运行时参考](save-format-and-runtime-reference.md) —— b101 完整编码规范、存储设备槽位表、全部 `persist.*` 键与版本号表、StorageManager 函数表、`libddnx`/`Saves`/`NxActivity` 接口表与全局指针总表。

- [固定样本与地址约定](#固定样本与地址约定)
- [App 全局状态机](#app-全局状态机)
- [前端状态机与 FrontEndDisplay](#前端状态机与-frontenddisplay)
- [SaveSlot 布局与元数据填充](#saveslot-布局与元数据填充)
- [存储设备、Profile 挂载与存档目录](#存储设备profile-挂载与存档目录)
- [磁盘 b101 元数据键与编码规则](#磁盘-b101-元数据键与编码规则)
- [方案 A：直达实现架构](#方案-a直达实现架构)
- [踩过的坑（复验与维护必读）](#踩过的坑复验与维护必读)
- [调试入口与回归验证](#调试入口与回归验证)

## 固定样本与地址约定

本文只对应以下 ARM64 Switch NSO（`exefs/main`）样本：

- 长度：`18,524,796` 字节
- SHA-256：`4f8e01a518ead95457aa153bf58977581e7066f1fa8df6eb80c2f427e71d0760`

下文**所有十六进制地址均为 NSO RVA**（运行时地址 = `B + RVA`，`B` 为 NSO 加载基址）。换算文件偏移（仅限有文件字节的段）：

| 段 | 文件起点 | 内存 RVA 起点 | 文件中长度 | 换算公式 |
| --- | ---: | ---: | ---: | --- |
| `.text` | `0x108` | `0x0` | `0xe66f30` | `file = RVA + 0x108` |
| `.rodata` | `0xe67038` | `0xe67000` | `0x2a2a4c` | `file = RVA + 0x38` |
| `.data` | `0x1109a84` | `0x110a000` | `0xa0ff8`（BSS 从 `0x11ab000` 起） | `file = RVA − 0x57c` |

注意区分仓库内两处不同约定：`FeaturePatch.java` 的 `Edit.offset` / `INTRO_OFFSET` 等是**文件偏移**；`battle_events.c` 与本文用的是 **RVA**（`B + RVA`）。

运行时内存映射差异：ARM64 真机上 `.text` 是 `r-xp`（大小 `0xe67000`）；在 x86_64 模拟器经 Berberis 等 native bridge 运行时，`text+rodata` 合并映射为 `r--p`（大小 `0x110a000`），紧接 `B+0x110a000` 的 `rw-p` 数据段。因此 `battle_events.c` 的 `locate()` 与本实现的 `locate_base()` 同时接受两种权限与尺寸；所有 hook 都只替换可写数据段（`rw-p`）里的虚表/GOT 指针，绝不修改代码页。

## App 全局状态机

### 状态变量与 `SetNextState`

- `B + 0xb1a8cde4`（u32）：**请求/下一状态**（`req`）。所有内联 `SetNextState(s)` 都是向该地址写 `s`（日志行号恒为 `4139` = `0x102b`，源 `game/app/app.cpp`，`__func__="SetNextState"`，格式串 `">>>>Transition to %s>>>>"`）。
- `B + 0xb1a8cde8`（u32）：**当前已提交状态**（`cur`）。正常运行的唯一写点在提交块 `0x8efdac`（`cur = req`）。
- `Darkest::UpdateStateInternal()`（RVA **`0x8e9780`**）：
  - 开头读 `(req, cur)`，`req == cur` 立即返回。
  - `req != cur` 时按 `req` 查跳转表（RVA `0xf18b44`，`u16` 偏移 ×4，基址 `0x8e9844`，下标 = `req − 1`）执行对应 case；case 内设 `w21` 为后续状态后统一跳到 COMMIT 块 `0x8efd98`。
  - COMMIT 提交 `cur = req` 后，若 `w21 != 旧 cur` 立刻链式 `SetNextState(w21)`（写回 `req`）。因此一次外部写入常常在同一帧内链式推进多步（实测写 `req=24` 后约 20ms 就到 `cur=1, req=2`）。
  - 离开状态 `cur ∈ {13, 26, 27}`（视频播放状态）时会在前置块写 `[0xb1a8d348] = 1` 并销毁 `[0xb19eb160]` 播放器。
- 初始状态：`Darkest::Start`（`0x8d9a10`，`0x8da430`）写 `req=21, cur=0`。

### `as_*` 28 状态入口与去向表

下表「进入 case」是 `UpdateStateInternal` 内 `req != cur` 时执行的 case 地址（没有专用进入逻辑的状态直接 COMMIT，每帧更新由主循环 Screen 分派 + `UpdateLogicInternal`（`0x8e6270`）等完成）：

| 值 | 名称 | 进入 case RVA | 进入后链式/后续去向 |
| ---: | --- | ---: | --- |
| 0 | `as_none` | 直接 COMMIT | — |
| 1 | `as_process_profile` | `0x8e9844` | `(cur=1, req=2)` |
| 2 | `as_load_campaign` | `0x8e9ea8` | `(2,2)` 停留；`load_campaign` worker 完成（原子字节 `[0xb1a8d028]`）后由 `UpdateLogicInternal`（`0x8e6f3c`）`SetNextState([0xb1a8cddc])` |
| 3 | `as_unload_campaign` | `0x8e9bd0` | `(3, 22)` 回前端 |
| 4 | `as_restart` | `0x8ea084` | 看旧 `cur`：8 → 6、19 → 18、其他 → 4 |
| 5 | `as_raid_load` | 直接 COMMIT | `(5,5)` |
| 6 | `as_raid_start` | `0x8ea0ec` | `(6,6)`；`load_raid` worker 就绪后进 `PostRaidStart` → `SetNextState(25)` |
| 7 | `as_raid_start_done_loading` | `0x8e9d10` | `(7, 8)` |
| 8 | `as_raid_update` | `0x8e9f14` | 副本运行态 |
| 9 | `as_raid_finish` | `0x8e9f30` | 按结算条件去 `27` / `10` / `14` |
| 10 | `as_raid_results_start` | `0x8ea204` | `(10,11)` 或 `(10,12)` |
| 11 | `as_raid_results_update` | 直接 COMMIT | `(11,11)` |
| 12 | `as_raid_results_finish` | `0x8ea154` | `(12,18)` 或 `(12,6)` |
| 13 | `as_end_game_sequence` | `0x8e99b4` | 播放器结束 → `SetNextState(3)` |
| 14 | `as_game_over_start` | `0x8e9e7c` | `(14,15)` |
| 15 | `as_game_over_update` | 直接 COMMIT | 计时 → `(15,16)` |
| 16 | `as_game_over_finish` | 直接 COMMIT | → `SetNextState(3)` |
| 17 | `as_raid_result_to_town_transition` | 直接 COMMIT | `(17,17)` |
| 18 | `as_town_visit_start` | `0x8e9b00` | 尾部 `SetNextState(19)`（`0x8e94b0`） |
| 19 | `as_town_visit_update` | `0x8e9994` | 小镇运行态 |
| 20 | `as_town_visit_finish` | `0x8e9f70` | 按分支去 `26` / `6` / `18` |
| 21 | `as_load_boot_assets` | `0x8ea008` | 正常 `(21, 22)`；若调试标志 `[0xb1a8ce7a]==1`（`skipfeflow`）则建硬编码 `profile_0` 预设后 `(21, 1)` |
| 22 | `as_fe_flow_start` | `0x8ea5f8` | 创建 FE（`0x8eaabc` 写入全局 `[0xb1a74e10]`）后 `(22, 23)` |
| 23 | `as_fe_flow_update` | 直接 COMMIT | 前端界面驻留态（含开屏视频、标题、存档页） |
| 24 | `as_fe_flow_finish` | `0x8ea40c` | **固定 `(24, 1)`**（先销毁 FE，再链式去 1） |
| 25 | `as_loading_screen_wait` | `0x8e9988` | 等待 LoadingScreen；完成后由 `0x8f434c` `SetNextState([LoadingScreen+0x2b0])` |
| 26 | `as_play_pre_raid_video` | `0x8e9b70` | 视频状态 |
| 27 | `as_play_post_raid_video` | `0x8eab00` | 视频状态 |

### 正常从存档页点击已有存档的状态链（动态实测）

冷启动（`skipIntro` 开）到副本中存档，实测 App 状态：

```text
21 as_load_boot_assets → 22 as_fe_flow_start → 23 as_fe_flow_update
  → (req=24, cur=23) → (cur=24, req=1) → (cur=1, req=2) → (cur=2)
  → 若 inraid==1：6 as_raid_start → 25 as_loading_screen_wait →（nxTouch 点屏）→ 7 → 8 as_raid_update
  → 若 inraid==0：直接 19 as_town_visit_update（小镇路径不经 25 停住）
```

`as_process_profile`（case `0x8e9844`）直接读全局 profile 目录名字符串缓冲 **`B + 0xb1a8ba41`**（`char[0x80]`）并挂载到存储槽 5（`0x6f9a70(mgr, 5, ...)`），所以「读哪个 profile」由全局 `0xb1a8ba41`（以及 `G` 元数据）决定，而不是单独存一个整数槽号。

## 前端状态机与 FrontEndDisplay

`FrontEndFlow` 是命名空间。`ProgressForwardInternal`（PFI）的 `this` 就是 **`FrontEndFlow::Screen::FrontEndDisplay*`**（`0x2440` 字节对象，单继承 `UI::Screen::Base`）。

### 全局指针与主要虚表槽

- 全局单例槽：**`[B + 0xb1a74e10]`**（`u64`）存 `FrontEndDisplay*`。写入于 case 22 尾部 `0x8eaabc`；销毁清零于 case 24 的 `0x8ea5ec`（或离开前端释放路径）。
- **FE 只在 App `23` 存活**。进入 `24` 后 FE 会被 `case 24` 主动销毁并清零全局槽；任何外部逻辑进入 `24` 之后都**严禁再读写 FE 地址**（`direct_save.c` 在进入 `PHASE_ENTERING` 前先清零缓存 `fe_addr`，后续只读常驻静态全局）。
- 主虚表地址点 `vp = B + 0x114b4a0`（虚表位于 `rw-p` 数据段 `[0x110a000, 0x11ab000)`，可在不写代码页的前提下做槽位原子 CAS）：
  - `+0x10`（slot 2）：`0x946660` `LoadAssets`（把 `+0x1418` vector resize 到 4 项）
  - `+0x48`（slot 9）：`0x9483f0` `InitializeInternal`（真入口 `0x9483f0`，不是旧的 FDE `+0xc` 分裂点）
  - `+0x58`（slot 11）：`0x949600` `Update(float dt)`（`s0` 为 dt；处理视频/淡入淡出缩放，在 `+0x1ba8 ∈ {4,10,11}` 时尾调 `vtable+0xa8` PFI）
  - `+0x60`（slot 12）：`0x949740` `PostPanelUpdateInternal` / 主步进计时函数（每帧在游戏主线程被调，`x0=this, s0=dt`；在 `cur==7` 时每帧调用 `vtable+0xa8` PFI，在 `cur==8` 时更新信封动画——方案 A 的每帧 tick hook 点就选在这个槽）
  - `+0xa8`（slot 21）：`0x94ea50` `ProgressForwardInternal`（真入口 `0x94ea50`，跳表 `0xf18baa` 共 12 项，`u16*4 + adr` 基址 `0x94edbc`）

### FrontEndDisplay 关键字段与 States

- `+0x1418 / +0x1420 / +0x1428`：`std::vector<SaveSlot>` begin/end/cap（分配 4 项，实际只填 `0..2` 三个正式槽）。
- `+0x1a94`（s32）：选中槽位下标 `selected_slot`（**状态 24 从这里读槽号**）。
- `+0x1ba8`（u32）：当前 `States`；`+0x1bd0`（u32）：目标 `States`（tween/fade 完成时由 `onFadeOutDone` 拷入 `+0x1ba8`）。
- `+0x140b`（byte）：fade 锁。为 1 且 `cur != target` 时 PFI 走 `"Skip ahead while fading"` 把 `target` 写回 `cur`。
- `+0x1414`：DLC/选项面板激活标志（影响 PFI 前置分支）。
- `+0x1ae0`：`0` 空闲 / `1` 模式框已建 / `3` 可确认读档 / `4` 槽已选。
- `+0x1d30`：内嵌于 `FE + 0x1ce0` 的 `AdditionalGameContent` 面板状态。只有 `+0x1d30 ∈ {0,5,6,7}`（掩码 `0xe1`）PFI 才进 States switch。

`States` 值（实测与跳转表交叉核对）：

| 值 | 名称 | case 块 RVA | 说明 |
| ---: | --- | ---: | --- |
| 0 | `SPLASH0` | `0x94edbc` | 开屏 logo 0 |
| 1 | `SPLASH1` | `0x94f69c` | 开屏 logo 1 |
| 2 | `SPLASH1` 延续 / 淡出 | `0x94f318` | 日志误复用 `SPLASH1` 字符串，设 target=4 |
| 3 | 初始化前置态 | `0x94f424` | stock 设 target=4；`FeaturePatch` 的 `skipIntro` 把这里入口 16B 改成 `cur=5,target=5; b 0x94f800` 直接进 PREAMBLE |
| 4 | `HOR_TRAILER` | `0x94f074` | 预告片阶段 |
| 5 | `PREAMBLE` | `0x94f800` | 结尾把 `cur` 自增为 6 |
| 6 | `START` | `0x94f93c` | **标题页驻留态**（显示 Campaign 按钮）。进入 6 说明 PREAMBLE 及 `Update` 内初始化已执行完 |
| 7 | `STEAM_SAVE_CHECK` | `0x94f510` | 存档检查，结束后自增到 8 |
| 8 | `SAVES` | `0x94faa8` | **存档选择页驻留态**。注意 PFI 的 case 8 块是「离开 SAVES 的出口动作」（自增 `cur` 到 9、播 `start_game`、起淡出 tween） |
| 9 | `INSANITY` | `0x94f234` | 若 `[0xb1a8cf79] bit0==0` 且 `SaveSlot[selected].+0x145 == 1`（已有存档）则直接写 App `next_state=24`；否则走新档 `INTRO_MOVIE` 分支 |
| 10 | `INTRO_MOVIE` | `0x94fa10` | target=11 |
| 11 | `POST_INTRO_MOVIE` | `0x94f050` | 写 App next=24 |

## SaveSlot 布局与元数据填充

`sizeof(SaveSlot) = 0xc10`（3088 字节）。内嵌 `Meta` 位于 `+0x148`（大小 `0xac8`）。已核实的字段（运行时 `SaveSlot*` 基址相对偏移）：

| 偏移 | 类型 | 含义 |
| --- | --- | --- |
| `+0x00` | `char[32]` | `"profile_N"`（设备目录名，点存档/状态 24 挂载与全局名拷贝都用它） |
| `+0x20` | `char[32]` | `"profile_N"` 第二份拷贝 |
| `+0x40` | `char[128]` | 显示地名（`inraid` 时格式化 `dungeon_name_%s`，如 `"Cove"`；非副本显示镇名） |
| `+0xc0` | `char[128]` | 地点键（`"cove"` / `"town"` 等；状态 24 把这里前 `0x20` 字节拷入 `G`） |
| `+0x140` | u32 | **week 周数**（来自 `persist.campaign_log.json`） |
| `+0x144` | bool | 信封展开/UI 状态（`+0x144==0` 时 `+0xac8` 显示占位串 `str_save_pre_click`） |
| `+0x145` | bool | **`hasSave`**：`persist.game.json` 存在且头 magic 为 `0xb101` 或 `'{'`（`SetupProfile` 中 `0x95317c` 写入）。判断槽位占用看这里 |
| `+0x146` | bool | `bAllDlcPresent`（`0x953580` 检查 DLC 列表得出） |
| `+0x148` | vptr | `Meta` 起点，首字段虚表为 `B + 0x114b590`（`UGCIdList`），**不是 b101 缓冲指针** |
| `+0x350 / +0x358` | `UGCId*` | **`applied_ugcs`（启用 mod）向量 begin/end**，元素步长 `0xc0`（192）字节（`+0x00 name[0x80]`、`+0x80 source[0x40]`）；状态 24 会拷进全局 `G` |
| `+0x570` | ptr | `persistent_ugcs.applied_ugcs_1_0` 历史向量 |
| `+0x790 / +0x798` | ptr | **DLC 列表 `dlc` 向量**（步长也是 `0xc0`，不要误当 mod 列表） |
| `+0x9b0` | ptr | `presented_dlc` 向量 |
| `+0x9c8` | `char[128]` | `raiddungeon`（如 `"cove"`、`"tutorial"`、`"none"`） |
| `+0xa48` | `char[128]` | **`game_mode` 难度/模式字符串**：原生 `romfs/modes/` 下有 `base`（Darkest）、`radiant`（Radiant）、`new_game_plus`；另有由 DLC/模式表加载的 `"bloodmoon"`（Stygian 在本构建里叫 Bloodmoon）等 |
| `+0xac8` | `char[128]` | **`estatename` 存档自定义名**（UTF-8，上限 32 个 UTF-8 字符） |
| `+0xb48` | `char[64]` | `date_time`（含尾部 `\n`） |
| `+0xc08` | float | `totalelapsed`（累计游玩秒数） |
| `+0xc0c` | bool | `Meta` 加载成功标志 |
| `+0xc0d` | bool | **`inraid` 副本进行中标志** |

### 槽位元数据的官方填充与读档函数

存储管理器 `StorageManager*` 单例指针在 **`[B + 0xb1a1c238]`**（逻辑设备槽 `0..9`，`w1` 参数是 `m_Devices` 下标，**存档当前用户设备固定是 `w1 = 5`**）：

- `0x6f9a70(mgr, w1=5, const char* profileName)`：**同步阻塞 `MountDevice`**。投递命令并自旋等待完成（游戏主线程上调用时会泵主线程存储任务 `0x6f8bf0`）。内部按名字找到已注册设备挂入槽 5 并设子目录 `profile_N/`（不存在会创建）。
- `0x6f88a0(mgr, w1=5)`：**同步 `UnmountDevice`**。
- `0x74c830(const char* subdir)`：**存档健康检查**（固定查槽 5）。检查 `subdir`（传 `NULL`/`0` 为当前 profile 根）下所有 `.*\.json$` 文件非空且首 4 字节为 `0xb101` 或首字节为 `'{'`，全通过返回 1；传 `"backup"` 则查 `<profile>/backup/`。
- `InitSlots`（`0x952df0`，`x0=FE, w1=slot`）：重置 `SaveSlot` 结构并写 `"profile_%d"` 到 `+0x00`。
- `SaveSlot::SetupProfile`（`0x9530e0`，`x0 = SaveSlot*`）：挂载无关的**纯槽元数据读取函数**（读 `persist.game.json` 解析进 `+0x148` Meta、week、name、mode、UGC/DLC 列表）。官方包装器 `SetEnvelopesStates(FE)`（`0x951d90`）就是对 0..2 循环 `InitSlots → MountDevice(5) → SetupProfile → UnmountDevice(5)`（尾部还会调用信封 UI 控件的 `"open"` 动画状态接口，所以**脱离 UI 手动单跑槽位时直接用内层四步而不要调带控件动画的外层或依赖 UI 回调**）。
- `0x951510(FE, slot)` = `PromptCorruptedSlot`（主档损坏时提供从 `backup/` 恢复的官方弹窗；选择备份会把 `0x27dcfa9="backup"`、`byte[0x27dcfc9]=1` 设上）。**正常直达前必须把 `byte[B + 0x27dcfc9]` 清 0**，否则加载器会去读 `backup` 前缀。
- 状态 `1 as_process_profile`（`0x8e9844`）恢复分支：
  - `inraid==1` 且 `game_json_ok` 时先调 `0x92a120` 校验 `<raid_save>persist.raid.json`（版本 `0xa021`）与 `persist.map.json`（版本 5）；通过则写目标态 `6`（恢复副本），否则**删除残留 raid/map/loading_screen 文件并回退小镇**。
  - `inraid==0` 直接目标态 `19`（小镇），并由 `0x909560` 清理残留 raid 文件。

### 新建与删除

- **新建**：固定复用 `profile_0..2`。空槽走信封点击 `0x95c0a0(FE, slot)` → DLC 面板（`0x954980` 为 DLC 面板构建/确认准备，非难度框本身）→ 模式选择 `ShowModeSelectDialog`（`0x950f80`）→ 选模式 lambda `0x9545d0`（写 `SaveSlot+0xa48` 模式、`+0xac8` 名字并弹名字输入框）→ 名字确认后 `ProgressForwardInternal` 按 `hasSave=0` 走 `INTRO_MOVIE` → `POST_INTRO_MOVIE` → App `24 → 1 → 2`，在状态 `2` 的 worker（`0x90cad0` / `0x909560` / `Meta::SaveToJson 0xac7cb0`）里首次写齐 `persist.*` 落盘。
- **删除（游戏内 Nuke）**：`PromptDeleteSlot` 回调向 `StorageManager` 投 `StorageRemoveDirectoryCommand`（`0x6fbda0`），删除 `profile_N/` 下**全部文件**（含 `backup/`），保留空 `profile_N/` 目录本身；随后 `FlushDeviceData` 提交。`libddnx.so` 的 `DeleteFile` 对 `nx/save` 下文件先把 `x` 改名 `x.old`，提交时把没有对应 `.tmp` 的 `.old` 真正 `unlink`；未提交就崩溃时下次挂载会恢复 `.old`、清理 `.tmp`。
- 因此启动器侧清空单槽只在**游戏进程 `:nx` 不在运行时**做（沿用 `canReplaceFiles()` 检查），先备份整个 `profile_N` 目录再删空其内容，不产生 `.old/.tmp` 恢复残留。

## 存储设备、Profile 挂载与存档目录

- 引擎 `save:/` 精确映射到 `<externalFilesDir>/nx/save/`，即 `/sdcard/Android/data/<包名>/files/nx/save/`（`libddnx.so` `nx_save_dir` 由 `nxStart` 按 `"%s/save"` 拼成，`nx_host_path` 按 `"%s/%s"` 映射）。不是旧 iOS/PC 迁移来源 `saves/Darkest`。
- 槽位固定 3 个：`profile_0`、`profile_1`、`profile_2`（原生只注册这 3 个；Java `Saves.NX_SLOTS = 3`，`SLOTS = 9` 只用于旧 iOS 存档导入迁移）。
- **单槽备份必须包含 `profile_N/` 下整个目录树（含 `backup/` 子目录）**：`profile_N/backup/` 是游戏自己的容错备份，`PromptCorruptedSlot` 读备份时会访问 `backup/<file>`。
- **绝不放进单槽备份/还原的全局文件**（在 `nx/save/` 根目录，不在 `profile_N/` 里）：
  - `persist.options.json`：全局画面/声音/语言等设置（设备槽 3 绑定根 `"save"`；`NxActivity.resolution()` 也直接读它）。
  - `global.json`：全局通关标记等（设备槽 4）。
- `profile_options` 不是独立文件，而是 `profile_N/persist.game.json` 内部的键。
- Java 层 `ru.darkest.port.Saves` 是包私有工具类（无 `0xb101` 解析器）：`nxRoot()` = `<external>/nx/save`，`nxTaken()` 只看 `persist.game.json` 或 `.old+.tmp` 是否存在，`setAside` 把旧目录挪到 `nx/save/replaced/<stamp>/profile_N`，`.port-moved-to-nx` 只是 Java 迁移器防重标记（原生 C++ 不读）。

## 磁盘 b101 元数据键与编码规则

存档文件（`.json` 后缀但内容多为二进制）首 4 字节为小端 `0xB101`（引擎开启 `textsave` 参数时也可写成明文 `{` JSON，文件头校验 `0x74c9c0` 两种都认）。格式与 `BinarySave.kt` 一致，下面列出标量编码与遍历规则；`SaveMetaReader` 同时支持 b101 和明文 JSON 两种存档格式。

- **标量值起点**：
  - 字符串和 int/float：键字符串（`entLen` 字节，含 `\0`）结束位置为 `keyEnd = blobOff + entOff[bi] + keyLen`；值起点 **`a = align4(keyEnd)`（按文件绝对偏移 4 字节对齐）**。字符串在 `a` 处是 `u32 长度(含 NUL)` + 内容 + `\0`；int/float 在 `a` 处为 4 字节小端。
  - **布尔 bool**：1 字节，紧跟在 `keyEnd`（**不**做 4 字节对齐，所以对 `keyEnd` 直接读字节；若在 `align4(keyEnd)` 读会读到下一个条目的首字节）。
- **对象节点映射（重要坑）**：B 表 `flags` 里的 `ai` 字段只有 **9 位**（`(flags >> 11) & 0x1ff`），当文件对象数超过 **511**（如 `persist.campaign_log.json` 有约 943 个对象）时位宽回绕，用 `flags >> 11` 反推 `bi → ai` 会全部错位！
  - 正确做法：A 表每条 16 字节为 `parent (i32), nameBi (u32), childCount (u32), subtreeSpan (u32)`，直接读 A 表第 2 个字段 `nameBi` 建立 `bi → ai` 映射（`nodeParent(ai) = -1` 为根）。遍历子项时从父节点 `nameBi + 1` 起走 `childCount` 次：若 `cursor` 在 `bi→ai` 反查表中是对象，则递归处理后 `cursor += 1 + nodeSpan(childAi)`（`subtreeSpan` 是**不含自身名字项**的 B 表跨度，所以步长是 `1 + span`），否则按标量处理 `cursor++`。
- 各文件关键键（读取实现见 `SaveMetaReader.kt`，纯 JVM 按需游标查找，不建树）：
  - `profile_N/persist.game.json`（根 `base_root` 直接子键）：
    - `estatename`（字符串，存档名）
    - `game_mode`（字符串，`"base"` / `"radiant"` / `"new_game_plus"` / `"bloodmoon"` 等）
    - `inraid`（bool，`keyEnd` 处字节）
    - `raiddungeon`（字符串，如 `"cove"`、`"tutorial"`、`"none"`；注意即使非副本中也可能保留上一次的区域键，所以界面显示「是否在副本中」要以 `inraid` 为准，非 `inraid` 显示小镇）
    - `totalelapsed`（float 秒，如 `74200.445` ≈ 20 小时 36 分）
    - `date_time`（字符串，如 `"2026/12/30 18:17:50\n"`，展示前 `trim`）
    - `applied_ugcs_1_0`（对象，子键 `"0"`, `"1"`… 各含 `name`、`source`，顺序即加载顺序——`BinarySave.appliedOrder` 已有实现）
  - `profile_N/persist.campaign_log.json`：**根节点直接有 `total_weeks`**（与 `chapters` 平级，值与游戏内 `Week N` 一致，如 `38`）。刚建还没打完序章的新档可能还没生成 `campaign_log.json`，此时 week 留空即可。
  - `profile_N/persist.roster.json`：根下 `heroes` 对象的直接子节点个数 = 名册英雄数。

## 方案 A：直达实现架构

代码位置：
- 原生（`:nx` 进程内运行）：`app/src/main/jni/direct_save.c`，编进 `libdd_battle.so`（JNI 类 `moe.ddlauncher.DirectSave`）。
- Kotlin 协调：`app/src/main/java/moe/ddlauncher/DirectSave.kt`（`object DirectSave`）。
- 启动入口：`AppViewModel.launchSlot(slot)` → `startLaunch(directSlot = slot)` → `launchGame(directSlot)`。

### 启动前准备（启动器主进程）

1. `launchSlot(slot)` 复用 `launchGame` 的完整准备：等旧 `:nx` 退出（未退则 kill）、MOD 预转换、贴图准备、`ModOrderSync.sync(ordered, slot)` **只写目标槽位的 `persist.game.json` 的 `applied_ugcs_1_0`**（并把 `groupStore.activeSlot` 设为该槽，保证后续按槽位排序一致）。
2. 本次启动调用 `FeaturePatch.apply(root, skipIntro = true)`（不修改用户持久化的 `skip_intro` 偏好；下次普通「启动游戏」会按用户原偏好恢复）。这样引擎跳过开屏视频，前端初始化直接走 `3 → PREAMBLE(5) → START(6)`。
3. 拉起 `ru.darkest.port.NxActivity` 时带 `Intent.putExtra("moe.ddlauncher.DIRECT_SLOT", slot)` 与 `START_MS`。普通 `launch()` 不带该 extra，**完全不安装直达钩子**。

### `:nx` 内执行（两阶段）

`NxPadProvider`（声明在 `:nx`）在 `onActivityStarted` 看到 `DIRECT_SLOT` extra 后调用 `DirectSave.start(ctx, slot)`（同一 intent token 去重）。

**阶段 1：游戏主线程安装与跳状态**
- 工作线程 `System.loadLibrary("dd_battle")` 并循环最多 20s 重试 `nativeInstall()`（NSO 映射在 `Activity.onStart` 后才出现，必须等映射就绪）。
- `nativeInstall` 通过 `/proc/self/maps` 找 NSO 基址 `B`（接受 `r-xp` `0xe67000` 或合并的 `r--p` `0x110a000`），核对：
  - FE 虚表 `+0xa8` 槽值 == `B + 0x94ea50`；`as_` 名表槽 8 字符串为 `"as_raid_update"`；
  - `0x94ea50`、`0x949740`（FE Update）、`0x95e950`（Campaign invoker）、`0x95c0a0`（信封点击）、`0x8ea40c`（App case 24 入口）首指令字与样本完全一致；
  - `eglSwapBuffers` GOT 指针存在。
  然后对 `eglSwapBuffers` GOT 槽与 FE 虚表 `+0x60` 槽（都在可写数据段）做**原子 CAS 替换**；任一步失败立即回滚并返回非 0（Java 退回普通手动启动，不报错阻断玩家）。
- 主线程分帧推进（FE `Update` 虚槽和 `eglSwapBuffers` 双入口，用 `atomic_flag` 防重入）：
  - 在 `as == 23` 且 FE 虚表校验通过时，通过全局槽 `[B + 0xb1a74e10]` 拿 `FE`，等 `States == 6`（`START`，PREAMBLE 已完成、原版 `SetEnvelopesStates` 已填充 `SaveSlot` 且 `"profile_0/1/2"` 槽名就绪）的第一次命中。
  - 若目标槽 `SaveSlot.hasSave (+0x145) == 1`：
    - 写 `FE->selected_slot (+0x1a94) = slot`
    - 清 `byte[B + 0x27dcfc9] = 0`
    - 先把内部 `phase` 切到 `PHASE_ENTERING`、清缓存 `fe_addr`（此后再也不碰 FE），**最后写 `[B + 0xb1a8cde4] = 24`**（`SetNextState(24)`）。
  - 状态机下一帧执行原版 case 24（`0x8ea40c`）：拷 `SaveSlot` Meta 进全局 `G`、写 `"profile_N"`、挂载槽 5、销毁 FE、链式 `SetNextState(1)` → 原版 `1 → 2` 加载 → 按 `inraid` 进副本（`6`）或小镇（`19`）。此时标题页透明度尚为 0，存档页根本没进，用户只看到黑屏转场/游戏读盘图。
  - 若目标槽是**空槽**（`hasSave == 0`）：没有可读的 `persist.game.json` 可直接恢复，退而走官方新建流程——调一次原版 Campaign 回调进 SAVES，稳定后调 `0x95c0a0(FE, slot)` 原版信封点击，由游戏官方 DLC/模式/命名界面完成建档（不替玩家决定难度）。

**阶段 2：读盘自动点屏与钩子卸载（Java 工作线程，不再依赖渲染帧率）**
- Java 工作线程每 120ms 轮询原生只读接口（只读常驻静态 App 状态，不碰 FE）：
  - `nativeInLoadingWait()`（`req == cur == 25`）为真且距上次点击 ≥ 1.1s：在 Android 主线程反射调用 `NxActivity.nxTouch`（`private static native (I[F)V`）发 `count=1, [LAYER_W/2, LAYER_H/2]` 再延时 110ms 发 `count=0`，用官方触摸输入通道跳过 `[TOUCH] the screen to Continue`。
  - `nativeDriverState()` 返回成功（原生检测到 `as=8`/`19` 稳定）或 Java 侧 `nativeReachedTarget()` 为真，或失败/超时（125s）：调用 `nativeUninstall()` **用 CAS 把两个数据槽都还原为原函数指针**，退出轮询线程。实测落地后检查 `FE` `Update` 槽与 `eglSwapBuffers` GOT 均已精确还原为原值；此后游戏内任何界面、返回标题菜单都不带我们的钩子。

## 踩过的坑（复验与维护必读）

1. **绝不能全堆扫描找 `FE`**：在堆页上直接 `ldr` 扫描时，游戏分配器线程并发 `munmap` 会在页边界造成 SIGSEGV（实测崩在 `nnMain` 扫描循环）。用固定全局槽 `[B+0xb1a74e10]` 配合虚表与 `maps` 可读区间校验即可零风险定位。
2. **不要跳进函数中段标签当回调用**：例如 `0x95dd4c` 依赖外层函数栈帧与寄存器，直接 `blr` 必崩。要内联复现其序列，或直接调真正的独立函数/invoker（如 `0x95e950` / `0x95e690`），本实现方案 A 干脆直接用官方 App 状态 24 入口，连中段都不用碰。
3. **菜单静态页 `eglSwapBuffers` 会被移植层降频**：无动画时可能几秒才 swap 一帧，且累计 `stable_ms += min(dt, 200)` 会把 1s 稳定等待放大成 30s。因此方案 A 主要靠每帧跑的 `FrontEndDisplay::Update`（`+0x60` 槽）驱动前端段，读盘段交给 Java 120ms 轮询；所有时间阈值都用**墙钟差值**而不是累加 `dt`。
4. **`ProgressForwardInternal` 不是每帧空跑函数**：在标题静止时直接写 `+0x1ba8 = 9` 不会触发任何逻辑（画面把按钮藏起来干等），且 raw 调 PFI 不走 `onFadeOutDone` / 焦点回调会卡住 tween。这正是方案 A 改用 App 层 `SetNextState(24)` 而不碰前端 `States` 的原因。
5. **不在 FE 生命周期外访问 FE**：`24` 状态会 `delete FE` 并清零全局槽。缓存的 `fe_addr` 只能在确认 `as_req == as_cur == 23` 时使用；写 `next_state=24` 之前必须先切走内部阶段并清缓存指针。
6. **`.eh_frame_hdr` 的 `datarel` 基址**是相对 `.eh_frame_hdr` **段首**（不是表体首，差 12 字节），按错会让函数起点整体后移导致反汇编截断；另外部分函数在 `.eh_frame` 还有冷块 FDE 分裂点（如 `0x94ea5c` 在 `0x94ea50` 内），函数真入口要用虚表指针 / `bl` 目标交叉确认。
7. **B 表 `flags >> 11` 只有 9 位 `ai`**：超过 511 个对象的 b101 文件必须用 A 表 `nameBi` 反查映射。
8. **模拟器 x86_64 native bridge 与安装**：APK 若同时含 `lib/x86_64` 依赖库，PackageManager 可能把 `primaryCpuAbi` 选成 `x86_64` 从而不解压 `arm64` 的 `libddnx.so`；在模拟器安装需 `adb install -r --no-incremental --abi arm64-v8a`（`--no-incremental` 也避免增量安装漏提原生库）。模拟器里 NSO 代码页为 `r--p`，侧栏 `battle_events.c` 的 `locate()` 已兼容。

## 调试入口与回归验证

### ADB 调试

- 从启动器界面按槽位直达（等价于点第 `N+1` 张卡的「直接进入」，走完整的 MOD 同步与准备）：
  ```bash
  adb shell am start -n <包名>/moe.ddlauncher.MainActivity --ei directslot 0   # 0,1,2
  ```
- 直接带 extra 拉起游戏（跳过启动器 MOD 同步，仅用于原生链路调试）：
  ```bash
  adb shell am start -n <包名>/ru.darkest.port.NxActivity --ei moe.ddlauncher.DIRECT_SLOT 0
  ```
- 在已经活着的 `:nx` 进程里发起直达请求（注意：仅当游戏回到前端状态 23 时才会执行跳 24；在游戏副本内它不会热切换，请用启动器入口让它重启 `:nx`）：
  ```bash
  adb shell content call --uri content://<包名>.nxpad --method direct --extra slot:i:0
  ```
- 日志：
  - `adb logcat -s DirectSave` 看原生各阶段时间戳（`Plan A jump`、`entering: app state ...`、`PLAN A DIRECT ENTER SUCCESS`）。
  - `ddlauncher.log` 中 `[direct]` 标签记录 Java 协调结果。

### 已通过的实测（模拟器 Android 15 x86_64 + native bridge，样本 2.2.1 引擎）

- **副本中存档（`profile_0`，`inraid=1`）**：录屏抽帧确认点击启动器卡片「直接进入」后无标题页/存档选择页画面，启动后约 5~6.5s 落进 Cove 副本（原生驱动从启动到 `as=8` 4.07s）。
- **小镇存档（`profile_1`，`inraid=0`）**：不经过读盘等待页（直接 `24 → 1 → 2 → 19`），约 3.17s 进入小镇更新态（点击到画面约 5.7s），画面显示对应庄园 `The <estatename>`。
- **空槽（`profile_2` 等）**：自动打开官方 Activate DLC 面板，依次确认 DLC → 模式选择（Radiant/Darkest/Bloodmoon）→ 原生键盘起名确认后正常建档并进入游戏；`SaveMetaReader` 能读出新建档的 `estatename` 与模式。
- **单槽备份/还原 UI**：备份写入 `Documents/DarkestSaves/slot_<N+1>/`；游戏运行时还原被 `canReplaceFiles()` 拦截；游戏退出后还原成功且只替换对应 `profile_N`（含 `backup/` 子目录），其余槽位与根目录 `persist.options.json` 不动。
- 落地后原生侧 `FE Update` 与 `eglSwapBuffers` 两槽均 CAS 还原为原值；普通启动不安装直达钩子。
- 明文 JSON 存档兼容：`SaveMetaReader` 在真机上对纯文本 JSON 格式的 `persist.game.json` / `persist.campaign_log.json` / `persist.roster.json` 也正确读出存档名、Week、模式、小镇标签与 mod 数（临时测试目录验后已清理）。

换引擎版本时：重算全部 RVA 与首指令字指纹（尤其是 `0x8ea40c` 的 case 24 体与 `SaveSlot` 内嵌 Meta 偏移），更新 `direct_save.c` 顶部 `#define` 与 `install_hook` 校验表，跑 JVM 测试 `SaveMetaReaderTest`、`SlotSaveRepoTest`、原生 `battle_events_test` 和上面三条实测路径。


## Save & Exit 退回启动器与启动器侧 DLC / 新建档管理（后续迭代补充）

### 1. Save & Exit 官方链路与拦截点

游戏内小镇/副本暂停菜单「Save and Exit」对应 `UI::Panel::Menu::ShowBase` 回调（`0xe4f2a0` 跳转表）**action 7**（`0xe4f348`）：

1. `FlushSaveData(5, ToMainMenu::$_0, 1)`（`0x92a320`）先异步提交全部存档与 `.tmp/.old` 事务（`CommitSaveData` 完成）；
2. 完成回调 `Darkest::ToMainMenu()::$_0`（`std::function` vtable 地址点 `0x1148be0`，`operator()` 在 `0x92d4e0`）内联写 `req = 3 (as_unload_campaign)`；
3. `UpdateStateInternal` case 3（`0x8e9bd0`）执行卸载（`0x8dc090` / `0x8dc9b0`），在 COMMIT（`0x8efdac` `str w8,[x20,#4]` 写 `cur=req=3`，随后 `0x8efdf0` 写 `req=w21=22`）链式去 `22 (as_fe_flow_start)`；
4. case 22（`0x8ea5f8`）分配 `0x2440` 字节 `FrontEndDisplay` 并写全局槽 `[B+0xb1a74e10]`，进入 `23`。

实测 `cur=3, req=22` 窗口有时长达约 0.9s，有时仅约 60~80ms（下一拍立即建 FE 到 `cur=23`）。
因此 `ExitToLauncher`（`ExitToLauncher.kt` + `direct_save.c` 底部 `nativePrepare` / `nativeReadPacked`）采用**纯只读轮询、零 hook**：

- 只在 `nativePrepare` 校验 NSO 基址、case 3/22 入口指令字（`0x8e9bd0=0xf0002da0`、`0x8ea5f8=0x9400564e`）、COMMIT 指令（`0x8efdac=0xb9000688`）与 `as_` 名表槽 3/22/23 字符串；指纹不符直接停用，绝不误杀。
- 后台线程 **15ms** 轮询打包的 `(req, cur, quit_req)`（`quit_req` 字节 `B+0xb1a8ce8d`，暂停菜单退出分支会置 1）；`cur` 只可能是 `3` 当且仅当 case 3 已执行完并提交，**见到 `cur==3` 立即触发，不做多拍去抖**（去抖 2 拍会漏掉 60ms 窗口）。
- 兜底：记录 `sawUnload`（见过 `cur==3`）后若再进 `22/23` 立即触发。冷启动走 `21→22→23` 不经过 `cur==3`，`sawUnload` 恒为 false，绝不误触发。

退出动作 `exitNow`：主线程 `markCleanExit` → `startActivity(MainActivity)`（`NEW_TASK | CLEAR_TOP | SINGLE_TOP`）→ **`act.finish()`（绝不用 `finishAndRemoveTask()`：实测 `NxActivity` 与 `MainActivity` 在同一 task，后者会把启动器也移除退回桌面）** → 300ms 后 `DdLog.flush()` + `killProcess`（另有 2s 兜底硬杀线程防主线程卡死）。`MainActivity` manifest 设为 `sensorPortrait`，横屏游戏退回后稳定回竖屏。返回键「退出」对话框（`NxPadProvider.doExit`）也统一走 `exitNow`（保留 `nxBack()` 引擎收尾与撤回调）。

### 2. DLC 存储格式与移植层 DLC 补丁

- `SaveSlot.dlc` 向量在 `SaveSlot + 0x790`（begin/end/cap），`applied_ugcs` 在 `+0x350`；`case 24` 分别把 `SaveSlot+0x350` 与 `SaveSlot+0x790` 向量拷入 `G` 的 `+0x208`（`0xb1a8c150`）与 `+0x648`（`0xb1a8c590`）。
- `UGCId` 元素是 **POD `{char name[0x80]; char source[0x40];}`（共 `0xc0` 字节，vector 内部直接 `memcpy`/`memmove`）**；字符串末尾 NUL 之后的字节可能是未初始化栈残留，判读字符串务必按 NUL 截断。元素内存/回收使用引擎自己的 PLT：`operator new` `0xe65a00`、带尺寸 `operator delete` `_ZdlPvm` `0xe659a0`（第二参传 `old_cap - old_begin` 字节数，与 vector 自身释放代码 `0x8c28e4` 一致）。
- `persist.game.json` 根下 **`dlc`** 是启用 DLC 列表（每项 `{name, source="dlc"}`），`state 1` 每次加载经 `0xac8690` → `0xac79f0` 从文件重读；`presented_dlc` 里面还有**嵌套的另一个 `dlc`**（已展示过介绍的资料片列表，不要与根直接子键 `dlc` 混淆）。
- 空槽默认 `SaveSlot.dlc` 为 **9 项全开**：`color_of_madness, crimson_court, districts, flagellant, duelist, fires_edge, runaway, musketeer, shieldbreaker`（`source` 全为 `"dlc"`）。
- **引擎空列表省略节点**：当前启用 0 个 MOD 的存档，`persist.game.json` 根下**完全没有 `applied_ugcs_1_0` 节点**（根子键 14 个而非 15 个）。`BinarySave` 已改为缺节点时非空写入自动新建节点（MOD 节点插到 `persistent_ugcs` 前，`dlc` 追加到根尾部），全空且原本不存在则保持 `Unchanged`。写 `dlc` 用 `BinarySave.setDlc` / `ModOrderSync.writeDlc`，绝不改动 `persistent_ugcs` 历史表。
- 移植层（`libddnx.so`）已有的两处 DLC 补丁与本流程不同：`nx_load` 补丁表改 `0xe3f984`/`0xe3f988`（`"DLC on without asking"`：跳过副本解锁/续玩时的 DLC 确认弹窗 `confirm_dialog.cpp`）；`nx_slot_dlc`（`0xb7010`）hook `0x9583b0` 在存档选择页展开的信封旁画 DLC 按钮。二者都不是新建档的 Activate DLC 面板（`UI::Panel::AdditionalGameContent`）。

### 3. 启动器直接新建档（跳过菜单与 Activate DLC 弹窗）

空槽直达（`direct_save.c` `PHASE_PLAN_A` 收到 `hasSave==0` 且 Java `nativeStart` 传入了 `newName/newMode/newDlcs/newModTitles` 时）：

1. 在游戏主线程用上述 `replace_ugc_vec` 把启动器选好的 MOD（`name = project.xml <Title>`，`source = "mod_local_source"`）和 DLC（`name = dlc id`，`source = "dlc"`）写进 `SaveSlot+0x350` 与 `SaveSlot+0x790` 向量；拷贝 `estatename`（`+0xac8`）与 `game_mode`（`+0xa48`），置 `raiddungeon` 为 `"none"`、`inraid`（`+0xc0d`）为 `0`、`Meta.ok`（`+0xc0c`）为 `0`（后者对应拷到 `G.game_json_ok`）。
2. 写 `FE->selected_slot = slot`、清 `byte[BACKUP_OVERRIDE]`、切 `PHASE_ENTERING` 清 `fe_addr`，写 `req = 24`。`case 24` 拷完 Meta 销毁 FE 后进入 `1`；`state 1` 新建分支（`0x8ed24c` 复制 `scripts/starting_save/`、`0x8ed550..0x8ed604`）用模板加载后会**把先前 `G` 里的 `game_mode`、`estatename` 和向量列表写回覆盖模板默认值**，落盘 `persist.game.json` 并进入教程/小镇。
3. 未带 `newName` 的调试直拉（无新建配置 extra）仍走旧的官方信封点击打开 Activate DLC 面板兜底。

已实测落盘结果：预填 `name='embertest'`、`mode='radiant'`、关掉 `color_of_madness` 与 `crimson_court`（7 项 DLC）的新档，`persist.game.json` 精确写出对应 `estatename`、`game_mode='radiant'` 与 7 项 `dlc`，且直接落进战役（`as=8`/`19`），全程不出现标题页或 Activate DLC 窗口。Save & Exit 在小镇与副本均验证命中 `save_and_exit` 于 `cur==3` 退出、`MainActivity` 前台、无标题页帧闪现、`profile` 目录无 `.tmp/.old` 残留。


### 4. 难度模式与 DLC 联动、官方中文名与游戏语言

从运行中的引擎全局模式表（`[B+0xb1a8d050]` begin/end，`0xba7260` 加载，`ShowModeSelectDialog` 经 `0x92d730` 过滤）实测读出全部 **4** 个模式：

| mode id（`+0x00`） | `required_dlc`（`+0x280` name / `+0x300` source） | 中文名（本体 `schinese.loc2`） | 路径 |
| --- | --- | --- | --- |
| `radiant` | `""`（无要求） | **明耀**（`Radiant` → 明耀） | `modes/radiant/` |
| `base` | `""`（无要求） | **极暗**（`Darkest` → 极暗） | `modes/base/` |
| `new_game_plus` | `""`（无要求，无 `game_completed` 过滤） | **新游戏+**（NG+） | `modes/new_game_plus/` |
| `bloodmoon` | **`("crimson_court", "dlc")`** | **血月**（`Bloodmoon` → 血月，即 Stygian 在本构建的模式名） | `dlc/crimson_court/features/crimson_court/modes/bloodmoon/` |

`0x92d730` 过滤规则：`required_dlc.name` 为空则任何存档可选；非空则必须在 `SaveSlot.dlc`（`UGCIdList` 位于 `SaveSlot+0x588`，其 `+0x208` 向量即 `SaveSlot+0x790`）里找到 `name` 与 `source` 同时匹配的项，再按 `+0x345` 键去重并按 `menu_priority` 排序。
因此启动器 `GameDlc` 的 `availableModes(dlcIds)` / `sanitizeModeForDlc` 按同一规则过滤：未选 `crimson_court` 时隐藏 `bloodmoon`，已选 `bloodmoon` 被取消猩红庭院时自动回退到 `base`（极暗）。

官方简中 DLC 名称（取自 `schinese.loc2` 及 DLC 的 `schinese` 本地化文件）：猩红庭院、区域系统（提示 `启用区域系统DLC？`）、苦修者、决斗家、逃离者（提示 `是否启用逃离者？`）、浴火之锋（`rd_schinese.loc2` 精确对 `The Fire's Edge` → 浴火之锋）、火枪手、破盾者（`shieldbreaker_schinese.loc` 精确对 `Shieldbreaker` → 破盾者）；`color_of_madness` 官方提示写 `启用 Color of Madness？`（保留英文原名），启动器主标显示「疯狂之色」并附官方英文副标。

游戏语言：本体自带 `schinese.loc2`，`persist.options.json` 的 `data.values.language` 设为 `"schinese"` 即生效；`"default"` 跟随系统。`GameOptions.ensureChineseDefault(ctx)` 在启动游戏前对尚未初始化且 `language == "default"` 的用户写一次 `schinese`（带备份），记标记后不再覆盖用户在「游戏设置 → 语言」中的后续选择。
