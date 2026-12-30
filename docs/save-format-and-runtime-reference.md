# 存档格式、存储设备与移植层运行时参考

本文档是《Darkest Dungeon》Switch 移植版（样本 `exefs/main` SHA-256 = `4f8e01a518ead95457aa153bf58977581e7066f1fa8df6eb80c2f427e71d0760`）在**存档格式、存储子系统、`libddnx.so` 移植层与 Java 层（`ru.darkest.port`）**方面的完整数据参考，供启动器后续开发存档导入导出、元数据编辑、MOD 管理、云存档或调试探针时查阅。

所有 NSO 函数/变量地址均为 **RVA**（运行时 = `B + RVA`），`libddnx.so` 自身符号地址标明为「ELF vaddr」（两者不能混加）。逆向方法见[逆向方法论与工具链经验](reverse-engineering-methodology.md)，方案 A 直达设计见[存档直达逆向笔记](save-direct-research.md)。

## 目录

- [一、b101（`hierarchical_file`）二进制树规范](#一b101hierarchical_file二进制树规范)
- [二、存档目录、设备槽位与文件归属](#二存档目录设备槽位与文件归属)
- [三、各存档文件的内容、键与格式版本](#三各存档文件的内容键与格式版本)
- [四、存储子系统函数（StorageManager / Mount / Flush / 文件读写）](#四存储子系统函数storagemanager--mount--flush--文件读写)
- [五、Profile 全局对象与 GameMetadata（G）](#五profile-全局对象与-gamemetadata-g)
- [六、`libddnx.so` 移植层内部机制与导出符号](#六libddnxso-移植层内部机制与导出符号)
- [七、Java 层 `ru.darkest.port` 参考](#七java-层-rudarkestport-参考)
- [八、核心全局指针槽汇总](#八核心全局指针槽汇总)

---

## 一、b101（`hierarchical_file`）二进制树规范

引擎存档文件虽然扩展名几乎都是 `.json`，但原生默认格式是二进制树，magic 为小端 u16/u32 `0xB101`。当命令行/参数开启 **`textsave`**（`ParseArguments` 置 `byte[0xb1a8ca42] = 1`）时也会写**明文 JSON**（首非空白字节 `'{'`）。因此文件头检查函数 `0x74c9c0` 同时接受两种：

- 首 4 字节 `*(u32*)buf == 0xb101`；**或**
- `buf[0] == 0x7b`（`'{'`）。

本启动器读取存档时遵循同样规则：`SaveMetaReader` 与 `ModOrderSync` 先看 magic/首字符分流 b101 或 `JSONObject`，不要假定所有 `.json` 都是 b101。

### 1.1 文件头（64 字节 `0x40`）

| 偏移 | 类型 | 字段 | 实测样本值 / 说明 |
| ---: | --- | --- | --- |
| `0x00` | u16 | magic | `0xB101` |
| `0x02` | u16 | flags | 常为 0 |
| `0x08` | u32 | ? | `0x40` |
| `0x10` | u32 | A 表字节数 | `countA * 16` |
| `0x14` | u32 | `countA`（对象节点数） | 例如 `persist.game.json` 为 215，`persist.campaign_log.json` 为 943 |
| `0x18` | u32 | `aOff`（A 表文件偏移） | `0x40`（64） |
| `0x2c` | u32 | `countB`（B 表条目数，含键与标量值） | `persist.game.json` 为 649 |
| `0x30` | u32 | `bOff`（B 表文件偏移） | `0x40 + countA * 16` |
| `0x38` | u32 | `blobSz`（blob 区字节数） | — |
| `0x3c` | u32 | `blobOff`（blob 区文件偏移） | `bOff + countB * 12`（**恒为 4 的倍数**，因为 `0x40`、`16*countA`、`12*countB` 都是 4 的倍数） |

注意 `0x20..0x2b` 和 `0x2c` 之间不要错读字段顺序：按 `0x10 aSize, 0x14 countA, 0x18 aOff, 0x2c countB, 0x30 bOff, 0x38 blobSz, 0x3c blobOff` 读（与 `BinarySave.kt` 一致）。

### 1.2 A 表与 B 表结构（含 9 位宽度大坑）

- **A 表**：`countA` 项，每项 **16 字节**（`<4I` 小端）：
  - `+0x00` `s32 parent`：父对象在 A 表的下标 `ai`；根节点为 **`-1`**。
  - `+0x04` `u32 nameBi`：**该对象名字字符串在 B 表的下标 `bi`**（构建 `bi → ai` 反查表的可靠依据！）。
  - `+0x08` `u32 childCount`：直接子项个数（子项包含有名字的对象和标量值，按 B 表顺序排列）。
  - `+0x0c` `u32 subtreeSpan`：**该对象子树在 B 表里的跨度（不含自身名字 B 项）**。从某个子对象在 B 表的起始下标跳到下一个兄弟项的步长是 **`1 + subtreeSpan`**。
- **B 表**：`countB` 项，每项 **12 字节**：
  - `+0x00` `u32 hash`：键名的哈希（`h = h * 53 + (byte & 0xff)`，见 `BinarySave.kt` `hash()`）。
  - `+0x04` `u32 blobOffset`：该条目在 blob 区内的**相对字节偏移**（字符串键从 `blobOff + blobOffset` 处开始，以 `\0` 结尾）。
  - `+0x08` `u32 flags`：
    - 位 `0..1`：低两位 `flags & 3 == 1` 表示对象项（但是**枚举直接子项时不靠它判断对象，而靠 B 下标是否出现在 A 表 `nameBi` 集合里更稳**）。
    - 位 `2..10`（`(flags >> 2) & 0x1ff`）：**键字符串长度 `keyLen`（含结尾 NUL，最大 511）**。
    - 位 `11..`：`ai` 索引字段——**注意只有低 9 位有效，超过 511 个对象后回绕**，因此**绝对不要用 `(flags >> 11) & 0x1ff` 反推对象 A 下标**（超过 511 个对象的文件如 `persist.campaign_log.json` 会全部错位；读 A 表 `nameBi` 才永远正确）。

### 1.3 树遍历游标算法（经过实测样本核对）

对某个对象节点 `parentAi` 枚举其直接子项：

```text
pbi = aToB[parentAi]            // 来自 A 表 nameBi 字段
cursor = pbi + 1
重复 childCount(parentAi) 次:
    if cursor in biToAi:        // cursor 是某个 A 表对象节点的 nameBi
        cai = biToAi[cursor]
        处理子对象 cai（键名在 cursor 处）
        cursor += 1 + subtreeSpan(cai)
    else:                       // 标量值项（键 + 内联值共占一个 B 表项）
        处理标量 cursor（键名在 cursor 处，值按下面规则读）
        cursor += 1
```

验证：`persist.game.json` 根 `base_root` `count = 15`，用此算法读出的 15 个子项精确为 `version, totalelapsed, inraid, raiddungeon, raid_save, estatename, game_mode, date_time, dd_options_altered, profile_options(对象), applied_ugcs_1_0(对象), persistent_ugcs(对象), presented_dlc(对象), dlc_init, dlc`。

### 1.4 标量值在 blob 里的字节编码

令：
- 条目键起始位置 `s = blobOff + entOff[bi]`；
- 键长 `kl = keyLen`（含结尾 NUL）；
- `keyEnd = s + kl`（键字符串最后一个 `\0` 之后的下一个字节位置，**未对齐**）。

| 值类型 | 起始位置 | 字节格式 | 实测示例 |
| --- | --- | --- | --- |
| **字符串 `string`** | `a = align4(keyEnd)`（按**文件绝对偏移**向上对齐到 4 的倍数，等价于 `(keyEnd + 3) and -4`） | `u32 n`（字节数**含**结尾 `\0`） + `n-1` 字节 UTF-8 + `1` 字节 `\0` | `"estatename"` `kl=11`、起点偏移使 `keyEnd` 已 4 对齐时，`10 00 00 00`（n=16）+ 15 字节中文 + `\0` |
| **整数 `int`** | `a = align4(keyEnd)` | 4 字节小端有/无符号整数 | `"version"` 在 `a` 处为 `02 00 00 00`（= 2），键后先补 0~3 个对齐零字节 |
| **浮点 `float`** | `a = align4(keyEnd)` | 4 字节 IEEE754 小端 | `"totalelapsed"` 在 `a` 处为 `39 ec 90 47` = `74200.445f` |
| **布尔 `bool`** | **`keyEnd`（紧跟键 NUL，不对齐！）** | 1 字节（`00` = false，`01` = true） | `"inraid"` `kl=7`，键后下一字节立即是 `01`，该 B 项总长 `8 = 7 + 1`；若在 `align4(keyEnd)` 处读就会读到下一个条目的首字节（如 `'r'` = `0x72`） |

因为每个条目在 B 表中紧密相连、值后不补齐（下一个条目的键直接从值末尾开始），判断字符串合法性时不要硬性要求 `a + 4 + n == nextEntryOffset`（允许尾部有对齐零填充），用 `1 <= n <= 65536`、`a + 4 + n <= fileSize`、末字节为 `\0` 且严格 UTF-8 无替换字符（不含 `U+FFFD`）校验最稳。

### 1.5 引擎读写 b101 树的代码（写档时复用引擎调用更安全）

- `0x74cb10(dev_slot, filename, expected_version, flag)`：同步读取。打开文件并检查头（`0x74c9c0`），构造 `0x78` 字节的树包装对象（构造器 `0x6e7690`），**读取根下 `"version"` 整型字段与 `expected_version` 比较**（`0x74ccd4` 处 `cmp w1, w21`），版本不符返回空。返回对象用 `obj->vtable[+8]` 释放并递减 BSS 计数器 `[0x27dcfd0]`。
- `0x74fd40(dev_slot, filename, version, ...)`：同步写文件包装。
- `0x74c9c0(dev_slot, filename)`：轻量头检查（先 `0x6fa830` 查文件存在且 `size != 0`，再读前 4 字节检查 `0xb101` 或 `'{'`），不解析全文。
- `0xac8690` / `0xac89b0` / `0xac7cb0`：`GameMetadata`（`Meta`/`G`）与 `persist.game.json` 的序列化/反序列化函数（`0xac7cb0(G, w1=..., w2=..., w3=..., w4=..., w5=...)` 把 `G` 写回 `persist.game.json`）。

---

## 二、存档目录、设备槽位与文件归属

### 2.1 磁盘目录（唯一原生读取根）

原生 `save:/` 映射到 **`<externalFilesDir>/nx/save`**：
```
/sdcard/Android/data/<包名>/files/nx/save/
├── persist.options.json          # 【全局共享】画面/声音/语言等设置（明文 JSON：{"version":1,"data":{"values":{...}}}）
├── global.json                   # 【全局共享】game_completed、邮件订阅标记等（设备 4）
├── persist.tutorial.json         # 全局教程开关标记（设备 4/5/9 都可能出现，非战役进度核心）
├── replaced/                     # 仅 Java Saves.setAside 导入时存放的旧槽备份（原生游戏不读）
└── profile_0/ profile_1/ profile_2/   # 【三个正式存档位】
    ├── persist.game.json
    ├── persist.campaign_log.json
    ├── ...（其他 persist.* 与 novelty_tracker.json，见下表）
    └── backup/                   # 【游戏自身的容错备份目录】内含主档副本，属于该槽数据
```

- 原生只注册 **3 个 profile 设备**：`profile_0`、`profile_1`、`profile_2`（`NXUserServices::vfunc[0]` = `0x8c2d80` 硬编码循环 `0..2` 创建）。Java `Saves.NX_SLOTS = 3`；`Saves.SLOTS = 9` 只用于旧 iOS/PC 版 `profile_0..8` 迁移。
- **`profile_3..8` 隐藏槽**：`Saves.placeIosProfiles` 迁移时会把多出来的 `profile_3..8` 当作隐藏旧槽处理，不属于正式槽位。
- **单槽备份/还原范围**：完整复制/替换 **`profile_N/` 整个目录树（含 `backup/` 子目录）** 即可，不多不少——不要包含也不要改动根目录的 `persist.options.json`、`global.json` 或其它槽。
- **不要遗漏 `backup/`**：游戏损坏回退与 `PromptCorruptedSlot` 对话框会读 `profile_N/backup/<file>`，只备份根目录 `persist.*` 会丢失游戏自带的安全副本。

### 2.2 存储设备与逻辑槽号（`w1` 参数不是 profile 编号！）

`StorageManager` 单例指针在 `[B + 0xb1a1c238]`（`0x1a80` 字节对象，创建于 `nnMain` `0x8b4334`）。内部按设备名 `hash53` 存设备 map，同时有逻辑设备槽数组 **`m_Devices` 在 `mgr + 0x18 + slot*8`**（`slot` 即各文件 API 的 `w0`/`w1` 参数）。

**设备注册**：启动时 `NXUserServices::vfunc[0]`（`0x8c2d80`）构造并 `AddDevice`（`0x6f9770`，命令 `StorageAddDeviceCommand` vp `0x1114968`、Execute `0x6fec70`）：
- 根设备 `"save"`（`NXUserStorageDevice`，虚表 `vp = 0x1147ac0`，大小 `0xa08`，设根 `"save:/"`）；
- 3 个用户 profile 设备 `"profile_0"`、`"profile_1"`、`"profile_2"`（`UserProfileStorageDeviceInterface`，虚表 `vp = 0x11479a8`，大小 `0x588`，其 `+0x548` 指向上面的根 `"save"` 设备，`+0x4a8` 起为设备名，路径处理时在自己的名字目录 `profile_N/` 下操作）。

启动初始化函数 `0x8c3050` 随后把根 `"save"` 设备绑定到多个逻辑槽位，把 `"profile_N"` 在需要时动态绑到槽位 5：

| 逻辑槽 `w1`（设备号） | 绑定的设备 / 用途 | 对应磁盘目录 | 常见读写文件 |
| ---: | --- | --- | --- |
| `1` | `"data"` 设备（rom 数据） | 游戏数据包目录（`rom:/`） | `scripts/starting_save/*.json`、语言/资源（只读） |
| `2`, `7` | `"save"` 根设备 | `nx/save/` | 启动时 `MountDevice`（`0x8c3154`、`0x8c3164`）绑定，具体读写按调用方 |
| **`3`** | **`"save"` 根设备** | **`nx/save/`** | **`persist.options.json`**（设备 3 读写；引擎内部按 JSON 读取 `data.values`） |
| **`4`** | **`"save"` 根设备** | **`nx/save/`** | **`global.json`**（如 `game_completed`、邮件订阅标记，写于 `0x8e9a08`）、根 `persist.tutorial.json` |
| **`5`** | **当前用户 profile 设备**（默认动态挂载，初始可指向某个 `profile_N`） | **`nx/save/profile_<当前>/`** | **几乎所有战役 `persist.*` 文件、`novelty_tracker.json`、raid 文件**（含 `backup/` 子目录） |
| `8` | `MPReceivedData` / `MPSendDataSink` | MP 数据目录 | 多人模式接收/发送数据 |
| `9` | MP / 辅助 / circus 设备（如 `"circus"`、MP progression 路径，受 `App+0x34a` 标志控制） | 辅助存储目录 | `persist.circus_estate.json`、`persist.mp_progression.json`、`persist.mp_progression` / `novelty_tracker_mp.json` 等 |

因此：
- **`MountDevice(mgr, w1=5, x2="profile_0")`** 的意思是“把名为 `profile_0` 的 profile 设备挂载到逻辑槽 **5**”，之后传 `w0 = 5` 的文件函数就都会作用在 `nx/save/profile_0/` 下。`w1 = 5` 不是“读 5 号槽”。
- `MountDevice` 执行时会先卸载 `m_Devices[5]` 上原有的设备引用、挂载新设备并通过设备虚函数设置子目录（以及按名字哈希匹配设备），是**同步阻塞**操作。

## 三、各存档文件的内容、键与格式版本

### 3.1 `profile_N/persist.game.json`（版本 `2`）

b101 二进制（`textsave` 下为明文 JSON），根 `base_root` 下直接子键（顺序大致固定，但解析必须按键名而非下标顺序）：

| 键名 | 值类型（b101） | 含义与取值 |
| --- | --- | --- |
| `version` | int（4B） | `2`（`0x74cb10` 的 `expected_version` 参数就是核对它） |
| `totalelapsed` | float（4B） | 累计游玩时长（秒），如 `74200.445` |
| `inraid` | bool（1B） | 当前是否处于副本中（决定是否尝试恢复 raid） |
| `raiddungeon` | string | 副本区域键（如 `"cove"`、`"ruins"`、`"weald"`、`"warrens"`、`"darkest"`、`"tutorial"`、`"none"`）。**注意非副本中也可能保留上次区域键，UI 要配合 `inraid` 判断** |
| `raid_save` | string | **raid 存档子路径前缀**（拼 `raid_save + "persist.raid.json"`；`G.raid_save` 读的就是它） |
| `estatename` | string | 存档自定义名字（UTF-8，如 `"极随便玩玩"`；默认 `"Darkest"`） |
| `game_mode` | string | 难度/模式 ID：`"base"`（Darkest）、`"radiant"`（Radiant）、`"new_game_plus"`（New Game+）、`"bloodmoon"`（Bloodmoon = Stygian + Crimson Court 限制）；其它自定义模式从 `modes/*/mode_settings.json` 加载 |
| `date_time` | string | 最后保存时间字符串，带尾部 `\n`，如 `"2026/12/30 18:17:50\n"` |
| `dd_options_altered` | bool（1B） | 玩法选项是否被玩家修改过 |
| `profile_options` | object | 含子对象 `values`，存该存档独立的玩法选项 |
| `applied_ugcs_1_0` | object | **当前启用 MOD 列表与加载顺序**：键 `"0"`, `"1"`… 每项含 `name`（project.xml `<Title>`）与 `source`（移植层固定为 `"mod_local_source"`）。键 `"0"` 优先级最高 |
| `persistent_ugcs` | object | 含 `applied_ugcs_1_0`，记录历史启用过的 MOD（新启用项追加尾部，重排时保留历史习惯） |
| `presented_dlc` | object | 已展示过的 DLC 列表 |
| `dlc_init` | bool / 值 | DLC 初始化标记 |
| `dlc` | object / 值 | DLC 相关记录 |

`profile_options.values` 下实测 12 个键：
`quest_select_warnings`, `provision_warnings`, `deck_based_stage_coach`, `curio_tracker`, `dd_mode`, `corpses`, `stall_penalty`, `deaths_door_recovery_debuffs`, `retreats_can_fail`, `multiplied_enemy_crits`（以上 10 个为 bool/int 值），以及 `town_events`（string，如 `"normal"`）和 `never_again`（string，如 `"strict"`）。

> **MOD 启用名与 source 匹配规则（血泪经验，与 `ModOrderSync.kt` 一致）**：引擎按 `name + source` 匹配 MOD（主 NSO `0x8bd988..0x8bd9b0`：`name` 取 `project.xml` 的 `<Title>`，`source` 固定写 `"mod_local_source"`）。如果存档里留的是 PC/Steam 旧写法（`PublishedFileId` + `"Steam"` source），引擎匹配不上，MOD 等于没启用，排序也不会生效。启动器改写时用 MOD 的 `<Title>` 作 `name`、`"mod_local_source"` 作 `source`。

### 3.2 其他 `persist.*` 关键文件与格式版本表

下表「格式版本」是引擎 `0x74cb10(dev, file, expected_version, ...)` 读取时传入的 `w2` 常量（与文件内 `version` 字段比较）：

| 文件路径（相对槽目录，除非标注根目录） | 设备槽 | 格式版本 | 内容与主要键 | 读取位置示例（RVA） |
| --- | ---: | ---: | --- | --- |
| `persist.game.json` | 5 | **2** | 见 §3.1 | 信封扫描 `0xac8734`（`0xac8690` 内）、state 1 `0x8ed570` / `0xac89e4` |
| `persist.campaign_log.json` | 5 | **2** | `version`, `chapters`（含各章节 `chapterIndex` 与反馈/掉落/章节子数据，实测有 45 个子项）、**根级 `total_weeks`**（与界面 Week 一致） | 信封 week 扫描 `0x9532d8`、`load_campaign` `0xaaa790` |
| `persist.estate.json` | 5 | **`0x22` (34)** | `version`, `tampering`, `wallet`（金币/资源，含 `amount`/`type`）, `trinkets`, `darkest_dungeon_trinket_unlocks`, `estate_items`, `endless_wave_highscore` 等 | `0xaa6750` 内 `0xaa6cc4` |
| `persist.roster.json` | 5 | —（独立加载器） | `version`, `nextGuid`, `dismissed_hero_count`, **`heroes`（对象，子键为 GUID 数字如 `"68"`, `"170"`，每项含 `hero_file_data` / `raw_data`）**, `last_party`, `highest_resolve_xp` | 独立函数 `0xae46b0` / `0xae5e50`（后者还处理 `persist.roster.network.json`） |
| `persist.quest.json` | 5 | **`0x2a` (42)** | 任务/副本任务进度 | `0xaa6750` 内 `0xaa783c` |
| `persist.town_event.json` | 5 | **`0x204` (516)** | 小镇事件与 `last_town_event_week` 等 | `0xaa6750` 内 `0xaa805c` |
| `persist.progression.json` | 5 | **`2`** |  progression / 升级序列（含 `number_of_weeks_*` 等） | `0xaa6750` 内 `0xaa97a0` |
| `persist.campaign_mash.json` | 5 | `1` | MASH（随机遭遇）池状态 | `0x90f8e0` 内 `0x921ef4` |
| `persist.journal.json` | 5 | `1` | 日志 / 笔记解锁 | `0x90f8e0` 内 `0x922620`，写 `0xb92dd0` |
| `persist.curio_tracker.json` | 5 | `1` | 奇物交互追踪 | `0x90f8e0` 内 `0x926af4` |
| `persist.game_knowledge.json` | 5 | `1` | 游戏内百科/技能知识解锁 | `0xaa6750` 内 `0xaab040` |
| `persist.upgrades.json` | 5 | `1` | 升级/铁匠铺解锁数据 | `0x90cad0` 内 `0x90da28` |
| `novelty_tracker.json` | 5 | `1` | 首次发现/新奇度追踪（非 `persist.` 前缀！单槽 zip 规整时若需 100% 还原应保留它） | `0x90cad0` 内 `0x90d7a8` |
| `persist.loading_screen.json` | 5 | **`3`** | `background_texture_path`, `title_id`, `tip_id`, `narration_entry_id`, `narration_audio_event_queue_tags`（存当前读盘页提示信息） | state 1 `0x8efc4c`（条件 `App+0x342==1 && App+0x349==0`） |
| `persist.raid.json` | 5（前缀 `raid_save`） | **`0xa021` (40993)** | 副本进行中状态：顶层含 `raid_instance`, `in_area`, `start_elapsed_time`, `torchlight`（float，如火把 94.0）, `ambush_start_torchlight`, `shard_consume_percent`, `areatile`, `last_room_id`, `in_doorway`, `party`, `stat_database`, `camp`, `inbattle`, `loot`, `has_mash_data`, `mash`, `number_of_flashbacks` 等 | 校验 `0x92a120`（`0x8ef...` 段）与恢复读取 `0xb99520`（`0xb99584`） |
| `persist.map.json` | 5（前缀 `raid_save`） | **`5`** | 副本地图房间/走廊/侦察状态（约 52KB） | `0x92a120`（版本 5）、恢复读取 `0xb99520`（`0xb995c0`） |
| `persist.tutorial.json` | 4（根）或 5/9 | — | 教程开关标记（`0xbaf670` 读，`0x8e64dc` 写 `w0 = flag\|4`） | `0xbaf670` / `0x8e64dc` |
| `persist.narration.json` | 5 | — | 旁白已播记录（约 40KB） | `UpdateStateInternal` `0x8efab8` 等（独立读函数 `0x934260`） |
| `persist.town.json` | 5 | — | 小镇建筑/城镇状态（独立函数加载） | `0xaf4830` / `0xaf72c0` |
| `persist.circus_estate.json` | 9 | **`0x22` (34)** | 角斗场/马戏团庄园状态（注意在设备 9 不在槽 5） | `0xaa6750` 内 `0xaa75d0` |
| `persist.mp_progression.json` | 9 | `2` | MP progression（设备 9） | `0xaa6750` 内 `0xaaa378` |
| `novelty_tracker_mp.json` | 9 | `1` | MP novelty（设备 9） | `0x90cad0` 内 `0x90d808` |
| **根目录** `persist.options.json` | **3** | 文本 JSON `version: 1` | `data.values`：游戏设置（含 `resolution` 数组等；`NxActivity.resolution()` 也直接读它） | `0x949988`（`w0=3` 读）、`0xe4a1fc`（`w0=3` 写） |
| **根目录** `global.json` | **4** | — | `game_completed`, `mailing_list_has_signed_up`, `mailing_list_reminder_year`, `mailing_list_reminder_day_of_the_year` | `0x8d9a10`（读）/`0x8e9a08`（`w0=4` 写） |

**关键理解**：
- `0x92a120()` 只把 `persist.raid.json` 和 `persist.map.json` 读出来验证能否按版本打开（读完立即释放临时树对象），真正恢复到内存是 `RaidStart` 阶段 `0xb99520` 完成的（把状态恢复到 `R + 0x5250` 对象，填充房间/战斗状态 `ROOM_VISITED`、`BATTLE_COMPLETED`、`MONSTER_DEFEATED` 等）。

## 四、存储子系统函数（StorageManager / Mount / Flush / 文件读写）

下表函数都在 NSO 内（ARM64 调用约定：`x0` 第一个参数，`w1` 第二个 int，以此类推）。标记「同步」的命令内部走 `StorageGate` / 自旋等待 done，**在游戏主线程上调用时会泵主线程存储任务队列（`0x6f8bf0`）**，所以可在游戏主线程直接调；不要在持有 IO 锁的内部 IO 线程里重入调用。

| 函数 RVA | 签名（参数） | 同步/异步 | 功能与内部细节 |
| ---: | --- | --- | --- |
| `0x6f9770` | `(x0=mgr, x1=dev)` | 同步 | `AddDevice`：投递 `StorageAddDeviceCommand`（vp `0x1114968`，Execute `0x6fec70`），按 `dev+0x4a8` 名字 `hash53` 注册进 map 并阻塞等完成 |
| `0x6f9a70` | `(x0=mgr, w1=slot_id, x2=设备名字符串)` | **同步阻塞** | `MountDevice`：投递 `StorageMountDeviceCommand`（vp `0x1114b50`，Execute `0x6ff9b0`）并自旋等待 done。内部把名为 `x2` 的设备绑定到 `m_Devices[slot_id]`，先卸载该槽旧设备、挂载新设备并调虚函数 `+0x18` 设子目录。对 `profile_N` 设备会映射到子目录 `profile_N/`（挂载即 `mkdir`） |
| `0x6f88a0` | `(x0=mgr, w1=slot_id)` | 同步 | `UnmountDevice`：投递 `StorageUnmountDeviceCommand`（vp `0x1114c50`，Execute `0x6ffe10`）卸载该逻辑槽设备并释放引用 |
| `0x6f9de0` | `(x0=mgr, x1=设备/字符串, x2=路径)` | 同步 | `StorageAddAlternateDirectoryCommand`（vp `0x1114928`）添加备选读取目录（state 1 给槽 5 添加 MOD/覆盖 alternate 目录用） |
| `0x6fa830` | `(x0=mgr, w1=slot_id, x2=文件名)` | 同步（走 Gate 屏障） | FileInfo 查询（内部 `0x6fa410` GetFileInfo）：返回 **`file_size != 0`**（非空文件为真） |
| `0x74c9c0` | `(w0=slot_id, x1=文件名)` | 同步 | `IsValidSaveFile` 文件头检查：非空且首 4 字节为 `0xb101` 或首字节 `'{'` 返回 1 |
| `0x74c830` | `(x0=subdir 或 NULL)` | 同步 | **硬编码检查槽 5** 下 `.*\.json$` 文件是否全部通过 `0x74c9c0`：`x0=0` 查根，`x0="backup"` 查 `backup/`。找到 0 个文件也返回 1；任一文件头坏返回 0。调用前必须先挂载目标 profile 到槽 5 |
| `0x74cb10` | `(w0=slot_id, x1=文件名, w2=expected_version, w3=flag)` | 同步 | `open_RestoreData`：读取 b101/JSON 并核对 `version` 字段 == `expected_version`。对槽 5 支持自动 `backup/` 回退逻辑（见下面三个标志字节） |
| `0x74fd40` | `(w0=slot_id, x1=文件名, w2=version, ...)` | 同步（写包装） | `open_SaveData` 包装：序列化 b101 树并写盘（例如 `0xac7cb0` 写 `persist.game.json` v2 走它） |
| `0x6fc0d0` | `(设备/槽参数, 文件名)` | 同步 | 删除文件（在 `0x909560`/`0x92a120` 里被用来删除损坏或不用的 `persist.raid.json` / `persist.map.json` / `persist.loading_screen.json`——**别把它当读取函数**！） |
| `0x6fbda0` | `(x0=mgr, x1=SaveSlot*（首字段为目录名）, x2=子路径字符串如 "")` | 同步阻塞 | 投递 `StorageRemoveDirectoryCommand`（vp `0x1114bd0`，Execute `0x6ffbb0`）递归删除目录下所有文件（`nn::fs::DeleteFile` 逐个删），保留空目录本身（游戏 Nuke 删除用） |
| `0x92a320` | `(w0=slot_id, x1=std::function<void(eFlushSaveDataResult)>*, w2=flag)` | **异步**（排队后返回，完成时调回调） | 存档 flush 队列包装（操作 `0xb1a8d6e8..0xb1a8d700` 请求队列），把设备脏页写盘/提交；`w2=1` 常用于退回标题/删除前的落盘提交。底层触发 `StorageFlushDeviceDataCommand`（Execute `0x6ff750`）→ `CommitSaveData` |

### 读取路径上的三个备份覆盖全局变量（紧邻的 BSS，容易记混）

在 `0x27dcfa9` 起连续存放，参与 `0x74cb10`（`open_RestoreData`）拼路径：

| 全局 RVA | 类型 | 含义 |
| ---: | --- | --- |
| `0x27dcfa9` | `char[32]` | 覆盖子目录字符串缓冲（静态初始化默认 `"backup"`）。当 `force_subdir`（`0x27dcfc9`）为 1 时，读取路径拼成 `<该字符串>/<原文件名>`（即 `backup/persist.xxx.json`） |
| `0x27dcfc9` | `u8`（`0x27dcfa9 + 0x20`） | **`force_subdir` / 使用备份覆盖标志**：1 表示强制读 `subdir_buf` 子目录里的备份。置 1 于 `PromptCorruptedSlot` 选备份回调（`0x953c70`/`0x953c94`）；**正常进档（`0x95dd9c`、`0x95e6ec`、`0x94f010`）必须清 0**，否则会去读 `backup/` 里的旧档 |
| `0x27dcfca` | `u8`（`+0x21`） | **信封扫描自动回退标志**：为 1 且 `force_subdir == 0` 时，若主文件 `0x74c9c0` 头检查失败会自动回退读 `"backup/<file>"`。`SetEnvelopesStates`（`0x951d90`）在扫描期间临时置 1、扫描结束（`0x951f2c`）清 0 |

### 原子写入与删除事务（`libddnx.so` 层的 `.tmp` / `.old` 语义）

`libddnx.so` 把 Switch 的 `nn::fs` 文件操作映射到宿主 POSIX 文件系统时做了事务保护：
- **写文件**：先写临时文件 `.tmp`（完成后 fsync/rename 替换正式文件）。
- **删除文件**：在 `libddnx` 的 `DeleteFile`（ELF vaddr 约 `0xac188` 附近逻辑）里，如果路径落在 `nx/save` 内，**不是立即 `unlink`**，而是先 `rename(path, path + ".old")`。
- **提交（`CommitSaveData`，ELF vaddr `0xaaeb0`）**：把所有没有对应 `.tmp` 的 `.old` 文件**真正 `unlink` 永久删除**。
- **下次挂载恢复**（挂载 `save` 时 `MountSaveData` 的 `nftw` 回调遍历目录，ELF vaddr `0xacc04` / `0xacd50`）：把没有对应正式文件的孤儿 `.old` 改回原名恢复，清理残留 `.tmp`。
- 实践结论：
  - 只要游戏进程正常退出/flush，目录里就不会有遗留 `.old`/`.tmp`；
  - 若在非运行状态做外部备份/还原，直接复制/替换整个 `profile_N` 目录最干净（原子目录改名 `rename` 换入新目录，下次挂载没有任何孤儿事务文件）；
  - 游戏内正在运行时的 `nxTaken`（Java）把「`persist.game.json` 存在」或「`.old` 与 `.tmp` 同时存在」都算占用，是兼容崩溃中途态的保守判断。

## 五、Profile 全局对象与 GameMetadata（`G`）

代码中很多全局字段位于 BSS 静态对象 **`App`（`Darkest` 命名空间的静态状态块，基址 `B + 0xb1a8ba40`，构造/清零函数 `0x1ea8c0`）** 内，并没有一个统一的堆分配 `App*` 单例指针。

### 5.1 `App` 内关键全局地址（RVA 绝对地址与相对偏移）

| 全局 RVA | 相对 `App(0xb1a8ba40)` | 类型 / 含义 |
| ---: | ---: | --- |
| `0xb1a8ba41` | `+0x01` | **`char profile_dir_name[128]`：当前/待加载 profile 目录名**（如 `"profile_0"`、`"default_profile"`）。由状态 24 从 `SaveSlot[selected]+0x00` 写入；状态 1 入口（`0x8e9870`）直接读它传给 `0x6f9a70(mgr, 5, ...)` 挂载设备 |
| `0xb1a8bd82` | `+0x342` | `u8` 加载/raid 存档分支使能标志（`==1` 才走读档/新建分支判断；`RaidStart` 里也检查它才尝试恢复 raid） |
| `0xb1a8bd89` | `+0x349` | `u8` 标志（state 1 若 bit0 置位则跳过读 `persist.game.json`/starting_save；前端 PFI 还用它做 `cur=6→8` 分发跳转，Campaign 按钮会清 0） |
| `0xb1a8bd8a` | `+0x34a` | `u8` 槽位 9 辅助设备挂载触发标志 |
| `0xb1a8bd8b` | `+0x34b` | `u8` 卸载/返回前端控制标志（`0x909560`/`as_unload_campaign` 读它） |
| **`0xb1a8bf48`** | `+0x508` | **`GameMetadata G` 全局实例地址**（结构见下表） |
| `0xb1a8ca10` | `+0xfd0` | `s32` 当前选中存档位下标（= `G + 0xac8`；状态 24 在 `0x8ea520` 写入 `FE->selected_slot`） |
| `0xb1a8ca40` | `+0x1000` | 存档读写参数结构基址：`+0`（`0xb1a8ca40`）传给读写的 flag/w1；`+2`（`0xb1a8ca42`）为 `textsave` 开关字节（`ParseArguments` 遇 `"textsave"` 置 1）；`+0x450`（`0xb1a8ce90`）传给 `0xac7cb0` 的 w3 |
| `0xb1a8cddc` | `+0x139c` | **`u32 post_load_next_state`：加载完成后要进入的 App 状态**（状态 1 写 `6`/`18`/`19` 等，`UpdateLogicInternal` 在状态 2 完成时读它做 `SetNextState`） |
| `0xb1a8d028` | `+0x15e8` | **`std::atomic<uint8_t>` 异步加载完成标志**（`ldarb`/`stlrb`；进状态 2/6/18 入口清 0，后台 worker 完成置 1） |
| `0xb1a8d0a0` | `+0x1660` | `u32` 加载/raid 子阶段状态 |
| `0xb1a8d660` | `+0x1c20` | 当前异步任务句柄指针（`"load_campaign"`/`"load_raid"`/`"load_town"` job；进入对应 state 时先取消旧任务再新建） |

### 5.2 `GameMetadata G`（基址 `G = B + 0xb1a8bf48`）内部偏移

`SaveSlot` 内嵌 `Meta`（位于 `SaveSlot + 0x148`）被状态 24 原样拷贝到这里（拷贝时跳过/处理 `UGCIdList` 内部虚表与 vector 指针）。从 `G` 读字段用以下偏移（**不要用 SaveSlot 偏移直接加在 G 上，二者的 Meta 起点差一个基址**；SaveSlot 的 `+0x148` 对应 `G+0`，所以 `G` 的偏移 ≈ `SaveSlot偏移 − 0x148`）：

| `G` 偏移 | 全局绝对 RVA | 字段 | 说明 |
| ---: | ---: | --- | --- |
| `+0x000` | `0xb1a8bf48` | `Meta` 头部/vptr | 对应 `SaveSlot+0x148` |
| `+0x008` | `0xb1a8bf50` | 列表名字符串 | 对应 `applied_ugcs_1_0` 名 |
| `+0x208`.. | `0xb1a8c150` 起 | `applied_ugcs` 向量与字符串 | 对应 `SaveSlot` 里 `+0x350` 向量等 |
| `+0x880` | `0xb1a8c7c8` | `char raiddungeon[0x80]` | 对应 `SaveSlot+0x9c8`（`0x9c8 - 0x148 = 0x880` 精确吻合！） |
| `+0x900` | `0xb1a8c848` | `char game_mode[0x80]` | 对应 `SaveSlot+0xa48`（`"base"` / `"radiant"` / `"new_game_plus"` 等） |
| `+0x980` | `0xb1a8c8c8` | `char estatename[0x80]` | 对应 `SaveSlot+0xac8` |
| `+0xa40` | `0xb1a8c988` | **`char raid_save[0x80]`** | `persist.game.json` 的 `raid_save` 键，raid 存档路径前缀（`0x92a120` 与 `0xb99520` 用它拼 `persist.raid.json`/`persist.map.json`，副本根 `R+0x5c92` 也是拷自这里） |
| `+0xac0` | `0xb1a8ca08` | `totalelapsed`（4 字节浮点/整数位） | 累计时长秒 |
| `+0xac4` | `0xb1a8ca0c` | **`u8 game_json_ok`** | `persist.game.json` 是否成功解析标志（`0xac8748` 写 1；状态 1 在 `0x8ed7ec` 判断它决定走继续还是新建） |
| `+0xac5` | `0xb1a8ca0d` | **`u8 inraid`** | `inraid` 值（状态 1 在 `0x8ed814` 读它决定恢复副本还是进小镇） |
| `+0xac8` | `0xb1a8ca10` | `s32 selected_slot` | 选中槽号（状态 24 写 `FE->selected_slot`） |

状态 1（`as_process_profile`，case `0x8e9844`）关键流程摘要：
1. 用 `0xb1a8ba41`（profile 目录名）`MountDevice(5, name)` 挂槽 5（若 `App+0x34a` 标志为 1 且不是 `"default_profile"` 还会构造带后缀的子串挂槽 9 辅助目录）。
2. 读 `persist.game.json` 更新 `G` 并设置 `game_json_ok` / `inraid` / `profile_options`；根据 `game_json_ok`、`App+0x342`、`App+0x349` 决定是「继续已有档」还是从设备 1（`rom:/`）的 **`scripts/starting_save/`** 复制初始文件新建（`0x8ed24c` 处逻辑）。
3. 若继续且 `inraid == 1`：调 `0x92a120()` 验证 `<G.raid_save>persist.raid.json`（版本 `0xa021`）与 `<G.raid_save>persist.map.json`（版本 5）；通过且 `[0xb1a8cf0c] == 0` 则写 `post_load_next_state = 6`（`as_raid_start`），否则清理 raid 残留文件并写小镇目标态。
4. 若 `inraid == 0`（小镇）：写目标态 `19`（`as_town_visit_update`），由 `0x909560` 负责在适当分支清理 raid 文件并保存 `persist.game.json`。
5. 跑 `CreateCampaignSystemsBeforeLoadingScreen` / `LoadCampaignAssetsBeforeLoadingScreen`（`0x8ee2c4`/`0x8ee350` 附近日志点）后 `SetNextState(2)`。

---

## 六、`libddnx.so` 移植层内部机制与导出符号

`libddnx.so` 是 ARM64 ELF（未完全 strip 动态符号表，导出大量 `nx_*` 和 `Java_ru_darkest_port_NxActivity_*` 符号）。反汇编它用 `llvm-objdump -T` / `llvm-objdump -d`（注意它的 ELF vaddr 与文件偏移换算看 program headers，**它自己的地址不能套 NSO 的 RVA 表**；运行时在进程里 `libddnx_base + ELF vaddr`）。

### 6.1 启动、NSO 加载与数据包目录

- `Java_ru_darkest_port_NxActivity_nxStart`（JNI 对应 `NxActivity.nxStart(String, String, String, int, int): boolean`）：初始化移植层、拼存档根 `nx_save_dir = "<externalFilesDir>/nx/save"`（`"%s/save"`），加载数据包。
- `nx_load` / `nx_start`：NSO 加载与启动函数。`nx_base`（导出全局变量）、`nx_size`（导出 `.bss` 8 字节全局 `0x12c0f8`）记录 NSO 基址与大小。
- NSO 导入符号表：导出全局 `nx_names`（`.data.rel.ro` 起始符号 vaddr `0x10e1c8`）与 `nx_names_count`（`0x110568`），以及函数 `nx_stub_called` 等——移植层把 NSO 的导入函数（HOS/标准库/EGL/OpenGL）映射到自己的 `nx_*` 实现或宿主库函数上。这就是为什么 NSO 里调用 `vsnprintf` 是通过 GOT 槽 `B + 0x119d068` 指向 `libddnx.so` 的 `nx_vsnprintf`，调 `eglSwapBuffers` 是通过 GOT 槽 `B + 0x119d550` 指向 `libddnx` 的 `nx_eglSwapBuffers`（vaddr **`0xb0db4`**）。
- 数据包目录分支：`NxActivity.data()` 检查 APK 内 `assets/nx` 文件数（≤1000 个时）改从 `<externalFilesDir>/nx` 读取；logcat（tag `dd`）会打 `nx: the APK carries 0 files of the data` → `nx: started true, the layer ...`。

### 6.2 文件路径映射与挂载

- 导出函数 `nx_fopen`（vaddr `0xadcfc`）、`nx_host_path`（vaddr `0xaa778`）、`nx_host_path` 按 `"%s/%s"` 拼接把 `save:/...` 映射到宿主机 `nx_save_dir` 路径。
- 挂载存档根：`MountSaveData`（libddnx vaddr `0xaae18`）把 `nx_save_dir` 挂为 `"save"` 根设备（`nn::fs::MountSaveData` 对应层）。设备路径处理函数 `nx_host_path` 遇到 `profile_N/...` 子路径时相对 `nx/save/` 拼成 `nx/save/profile_N/...`。
- 导出全局缓冲 `nx_save_dir`（`llvm-objdump -T` 查 `nx_save_dir` 符号，位于 `.bss`/`.data` `0x14efb8` vaddr 一带的 512 字节缓冲）。
- `nx_mods_dir`（Java `NxActivity.nxMods(String)` 设置）记录 MOD 扫描目录（启动器用 `Android/media/<pkg>/mods`）。移植层会扫描 `mods/` 下的 MOD 目录并对每个 MOD 固定登记 `source = "mod_local_source"`、`name = project.xml <Title>`；转换标记文件 `.port-switch`（MOD 目录内）标记已完成 Switch 格式转换，`.port-nx-original` 目录存原始备份（见 `Game.kt` / `ModPreconvert.kt`）。

### 6.3 每帧调度与菜单节流（为什么菜单里 `eglSwapBuffers` 变慢）

- `libddnx.so` 导出 `nx_menu_frame`（vaddr **`0xa7378`**）和 `nx_eglSwapBuffers`（vaddr **`0xb0db4`**）：移植层在菜单里会控制渲染帧间隔以省电/限帧，静态无动画时 `eglSwapBuffers` 回调间隔可达数百毫秒甚至数秒；游戏逻辑线程 `nnMain` 则持续按自身节拍跑。
- `nx_eglSwapBuffers` 函数原型（已读机器码验证）：`int nx_eglSwapBuffers(void* dpy, void* surface)`（`x0` = dpy，`x1` = surface，返回 EGLBoolean）。它内部有自己的帧率目标逻辑（logcat 打 `nx: fps target=%d`）。`pack.py` 的 `frame_runtime` 对 `libddnx.so` 打了帧率补丁（补丁后 SHA-256 为 `FPS_NX = eada420b...`），改它时注意不要跟 `pack.py` 的版本指纹冲突。
- 在 NSO 里 `egl*` 导入 GOT 槽位连续分布（`xrefs` 自 PLT/GOT 重定位表可查）：

| NSO GOT 槽 RVA | 导入符号 | `libddnx` 侧对应函数 vaddr（参考） |
| ---: | --- | ---: |
| `0x119d4e8` | `eglGetDisplay` | `0xb07e4`（thunk） |
| `0x119d4f0` | `eglInitialize` | `0xb07ec`（thunk） |
| `0x119d4f8` | `eglChooseConfig` | `0xb0800` |
| `0x119d500` | `eglCreateWindowSurface` | `0xb09f8` |
| `0x119d508` | `eglBindAPI` | `0xb07f8` |
| `0x119d510` | `eglCreateContext` | `0xb0bdc` |
| `0x119d518` | `eglMakeCurrent` | `0xb0cdc` |
| `0x119d520` | `eglTerminate` | `0xb07f0` |
| `0x119d528` | `eglReleaseThread` | — |
| **`0x119d550`** | **`eglSwapBuffers`** | **`0xb0db4`（`nx_eglSwapBuffers`）** |
| `0x119d908` | `eglGetProcAddress` | `0xb1184`（`nx_eglGetProcAddress`） |

### 6.4 触摸 JNI `Java_ru_darkest_port_NxActivity_nxTouch`（vaddr `0xaeda8`）

逆向它的机器码确认：
- JNI 签名：`void nxTouch(JNIEnv* env, jclass clazz, jint count /*w2*/, jfloatArray xy /*x3*/)`。
- 开头 `cmp w2, #4; csel w20, w2, w9(4), lt` 把处理上限钳到 **4 指**；`cmp w2, #0; b.le 0xaee70`：当 `count <= 0` 时**直接跳过 `GetFloatArrayElements` 分支**（所以抬起传 `count=0` 时传任何 `float[]` 都安全）并直接锁 mutex 更新抬起状态。
- `count > 0` 时调用 `env->GetFloatArrayElements`（JNI 函数表偏移 `0x668`）读取 `2 * count` 个 float 到栈上，然后 `pthread_mutex_lock` 把触摸点与时间戳（`clock_gettime(CLOCK_REALTIME or MONOTONIC)`）写入移植层触摸状态缓冲，按 `count == 1/2/3` 分发单指/双指/三指数据。
- 所以外部 Java 层调它（反射 `NxActivity` 的 `private static native nxTouch`）是**线程安全**的（内部有移植层 mutex），但仍建议在 Android 主线程调（与 `NxActivity` 自身一致）。

## 七、Java 层 `ru.darkest.port` 参考

反汇编方法：`~/Android/Sdk/build-tools/36.0.0/dexdump -d classes4.dex > classes4.dasm.txt`（**必须加 `-d` 才会输出 Dalvik 字节码指令，不加 `-d` 只有签名和行号表**）。`ru.darkest.port.*` 类名、方法名、字段名基本未混淆。

### 7.1 两个 Activity 与两套存档根（勿混淆）

| 类 | 存档根（经 `Saves`） | 槽位数 | 说明 |
| --- | --- | ---: | --- |
| `ru.darkest.port.NxActivity`（配合 `NxManagers`） | `<externalFilesDir>/nx/save`（`Saves.nxRoot`） | **3**（`NX_SLOTS`） | Switch 原生引擎实际用的路径，当前运行版 |
| `ru.darkest.port.MainActivity`（`ddport` 老启动/管理 Activity） | `<external>/saves/Darkest`（`Saves.root`） | 9（`SLOTS`） | 老版/PC/iOS 存档目录，主要作为迁移来源（`placeIosProfiles`） |

### 7.2 `NxActivity` 字段与 native 方法精确签名

关键 static 字段：`self`（当前 `NxActivity` 实例引用）、`LAYER_W`（int，逻辑层宽，如 1920）、`LAYER_H`（int，逻辑层高，如 1080）、`started`（boolean）、`starting`（boolean）、`touchXy`（`float[]` 触摸坐标缓冲）。视图类是内部类 `NxActivity$LayerView`（`SurfaceView`）。

native 方法（`access` 均含 NATIVE，多数为 `private static native`；调用需 `isAccessible = true` 反射或 JNI）：

| 方法名 | 精确签名 | 说明 |
| --- | --- | --- |
| `nxStart` | `(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;II)Z` | 启动原生引擎（参数路径/宽高类） |
| `nxSurface` | `(Landroid/view/Surface;)V` | 设置/清除渲染 Surface |
| `nxTouch` | `(I[F)V` | 触摸注入（`count` = 手指个数，`xy` 为 `2*count` 个 `0..LAYER_W/H` 逻辑层坐标） |
| `nxTouchSlop` | `(F)V` | 设置触摸 slop 阈值（逻辑层单位） |
| `nxPoint` | `(F)V` | 设置触控点/手指尺寸参数（`densityDpi / 4304f * LAYER_W / viewWidth` 计算） |
| `nxPad` | `(ZJIIIII)V` | 手柄状态注入：`(on, buttonsMask, lx, ly, rx, ry, vendor)`；按钮位掩码见下表 |
| `nxBack` | `()V` | 模拟手柄/系统 Back 注入（退出确认逻辑在 `ExitOverlay`/`NxPad` 里调它做引擎收尾） |
| `nxCall` | `(Z)V` | 通话/中断状态通知 |
| `nxApk` | `(Ljava/lang/String;Ljava/lang/String;)I` | 打开游戏 APK（返回 fd 供原生层读数据） |
| `nxMods` | `(Ljava/lang/String;)V` | 传入 MOD 目录路径 |
| `nxPerf` | `(ILjava/lang/String;)V` | 性能/排帧参数传递（帧率补丁用到负 fd 编码传递目标 FPS） |
| `nxScreen` | `(Ljava/lang/String;)V` | 屏幕信息更新 |
| `nxResolutionRevert` | `()V` | 恢复分辨率 |

`NxActivity` 手柄按钮位掩码常量（直接从字节码 `static final value` 读出）：

| 名称 | 值（十进制） | 名称 | 值（十进制） |
| --- | ---: | --- | ---: |
| `A` | `1` | `R` | `128` |
| `B` | `2` | `ZL` | `256` |
| `X` | `4` | `ZR` | `512` |
| `Y` | `8` | `PLUS` | `1024` |
| `STICK_L`（左摇杆按下） | `16` | `MINUS` | `2048` |
| `L` | `64` | `LEFT` / `UP` / `RIGHT` / `DOWN` | `4096` / `8192` / `16384` / `32768` |

Java 方法 `private void touch(android.view.View view, android.view.MotionEvent ev)`（实例方法）：
- 在非 `ACTION_DOWN`（`getActionMasked() != 0`）且非 `ACTION_CANCEL`（`!= 3`）时，先根据 `touchSlop` 和 `densityDpi` 调 `nxTouchSlop` 和 `nxPoint`；
- `ACTION_UP`（1）或 `ACTION_POINTER_UP`（6）时把要抬起的手指下标作为 `v2` 排除，然后循环收集其余手指坐标写进 `touchXy`，调用 `nxTouch(有效手指数, touchXy)`；`ACTION_UP` 时手指数为 `0`（走 `0x00ad` 分支调用 `nxTouch(0, touchXy)`）。
- `NxActivity` 还重写了 `dispatchKeyEvent`、`dispatchGenericMotionEvent`、`onBackPressed`（注册 `OnBackInvokedCallback` 等）。

### 7.3 `Saves` 与 `Saves$Node`（Java 自带存档导入导出工具）

- 两个类都是**包私有 `final`**（`package-private`），方法多为包可见 `static`（`access 0x0008`），无 `public` 方法，**且没有 `0xb101` 二进制解析能力**——它们只做文件级目录复制/移动。外部包（如 `moe.ddlauncher`）要调用需反射 `setAccessible(true)`，而且很多行为我们自己的 `SlotSaveRepo` 做得更干净（跨 SAF/zip、CRC 校验、回滚），这里列出供理解移植层行为与避免冲突。
- 常量：`EXPORT_DIR = "DarkestDungeon"`，`GAME = "persist.game.json"`，`MOVED = ".port-moved-to-nx"`，`NX_SLOTS = 3`，`SLOTS = 9`。
- `Saves$Node` 字段：`id: String`、`name: String`、`tree: Uri`（SAF 树 Uri）、`dir: boolean`；构造器 `(Uri, String name, String id, boolean dir)`（字节码 locals 核对参数顺序为 `(tree, name, id, dir)`），方法 `uri()` 返回基于 tree 构建的文档 Uri。

`Saves` 静态方法一览（按字节码核对）：

| 方法签名 | 功能 |
| --- | --- |
| `nxRoot(Context): File` | `<externalFilesDir>/nx/save` |
| `root(Context): File` | `<external>/saves/Darkest` |
| `nxTaken(File root, int slot): boolean` | `<root>/profile_<slot>/persist.game.json` 是文件，**或** `.old` 与 `.tmp` 同时是文件 → true（不读内容） |
| `taken(File root, int slot): boolean` | 仅判断 `persist.game.json` 是文件（旧根用） |
| `slotOf(String name): int` | `"profile_"` 前缀后解析整数 `0..8` 返回，否则 `-1`（允许 0..8，是否限 <3 看调用方） |
| `isProfile(Context, Node): boolean` | SAF 子项里存在名字为 `persist.game.json` 的文件 |
| `top(Context, Uri): Node` | 从 SAF tree Uri 构造根节点（查询 `_display_name`） |
| `children(Context, Node): List<Node>` | 用 `ContentResolver.query` 枚举 SAF 子文档为 `Node` 列表 |
| `findProfiles(Context, Node, int depth, List): void` | 递归找存档目录（`slotOf(name) >= 0 && isProfile` 即收录不再下钻；调用方初始深度传 `3`） |
| `copyIn(Context, Node, File dst): int` | 把 SAF 目录递归复制到本地目录：**只跳过 `.vdf` 后缀**（不调用 `skipped()`，所以若误选包含 `persist.options.json` 的根目录导入，它也会把根级 `persist.options.json` 拷进去）；每文件先写 `.incoming`、`fd.sync()` 再 `renameTo` 正式名 |
| `copyOut(Context, File src, Uri dstTree): int` | 本地目录递归导出到 SAF tree：跳过 `.tmp`、`.old`（内联检查这两个后缀）；目录用 MIME `"vnd.android.document/directory"` 创建 |
| `setAside(File root, int slot, String stamp): File` | 把 `<root>/profile_<slot>` 整个目录 **`renameTo`** 移到 **`<root>/replaced/<stamp>/profile_<slot>`**（纯目录改名不复制，旧槽不丢；源不存在返回 null） |
| `place(File src, File dstRoot, int slot, String stamp): File`（private） | 内部安全落位：`copyTree`（调 `skipped` 跳过 `.tmp/.old/persist.options.json/.port-moved-to-nx`）到 `profile_<slot>.incoming` → 旧目录经 `setAside` 挪入 `replaced/`（空目录直接删）→ `.incoming` 改名落位 |
| `placeIosProfiles(Context): String` | 启动迁移器（在 `NxActivity` `onCreate` 工作线程 lambda 中、`NxMods.prepareAll` 之前调用）：把 `saves/Darkest/profile_0..8` 迁移进 `nx/save/profile_0..2`（满槽时导出到 Downloads 或挪入 `replaced/`），并在已迁移源目录内写 `.port-moved-to-nx` 标记防重复迁移；也处理 `nx/save/profile_3..8` 隐藏目录 |
| `skipped(String name): boolean`（private） | 按 basename 判断跳过：`.tmp` 后缀、`.old` 后缀、`persist.options.json`、`.port-moved-to-nx` |
| `mark` / `stamp` / `sameFile` / `copyTree` / `deleteTree` / `pump` / `export` / `exportTree` / `exportMime` / `mimeOf` | 辅助函数：`.port-moved-to-nx` 是两行 UTF-8 文本路径标记（**原生 C++ 完全不读它**）；导出到 `Download/DarkestDungeon/...`（API ≥29 走 MediaStore，低版本走 media 目录）并跳过 `skipped` |

`NxManagers` 导入存档的做法：先用 `setAside` 把旧槽挪进 `nx/save/replaced/<stamp>/profile_N`，再用 `copyIn` 复制新目录到目标 `profile_N`——UI 提示 `"The game reads the slots when it starts - restart it."`（**引擎只在启动/进入前端扫描时读存档目录，游戏运行中改目录必须重启游戏**——这也是我们启动器单槽还原要求游戏进程不在运行、直达前杀掉旧 `:nx` 进程的根本原因！）。

## 八、核心全局指针槽汇总

以下地址均为 **RVA**（读法：`u64 addr = *(u64*)(B + RVA)` 得到对象指针；除非特别标为对象直接内嵌，表内都是**存对象指针的槽地址**）。已交叉核对写入点与使用上下文：

| 槽位 RVA（`B +`） | 指向对象类型 | 说明与生命周期证据 |
| ---: | --- | --- |
| **`0xb1a74e10`** | `FrontEndFlow::Screen::FrontEndDisplay*`（`FE`） | 全局单例槽。case 22 创建 `0x2440` 字节对象（vptr = `B+0x114b4a0`）并在 `0x8eaabc` 写入；case 24 在 `0x8ea5ec` 销毁并清零。仅在前端 App `23` 存活期间有效 |
| **`0xb18ebd18`** | `Campaign*`（`Campaign::g_pCurrent`） | 伴随断言 `(g_pCurrent != nullptr)` 和字符串 `"Campaign does not exist."`（`game/state.campaign/campaign.cpp`）。在 `load_campaign` worker（`0x90cad0` 内联 `CreateCampaignSystems`）完成创建时 `0x90e5bc` 写入。**不是副本根 `Raid*`** |
| **`0xb1a23990`** | `Raid*`（副本根 `R`） | 副本根对象指针（`raid-sidebar-research.md` 已大量使用）。成员 `R+0x5c92` 为 raid 存档路径前缀，`R+0x5250` 为恢复的 raid 存档状态对象（`0x350` 字节） |
| `0xb1a1f668` | `RaidUI::Screen::RaidDisplay*`（`D`） | 副本 UI Display 对象指针；虚表槽 `B+0x1187040` 为 `Update`（原函数 `0xd54370`） |
| `0xb1a8d710` | `TownUI::Screen::TownDisplay*` | `InternalMain` 在 `cur == 19 (as_town_visit_update)` 时读取它做 Screen 更新（`0x8b19c8`） |
| **`0xb1a69448`** | **`LoadingScreen*` 实例指针** | `Darkest::Start` 在 `0x8db12c`（`str x19, [x8, #0x448]`，`x8` 页基址 `0xb1a69000`）创建写入。成员：`+0x2b0` 加载完成后要切到的目标 App 状态（`u32`）、`+0x2b5` `DoneLoading` 标志字节、`+0x2b4`/`+0x25c` 过渡标志字节。注意在 `App` 的 `UpdateLogicInternal` 里也有 `App+0x448` 形式的成员/别名访问写法（以页基址 `0xb1a69000` 核对实际地址） |
| **`0xb1a1c238`** | **`StorageManager*`** | 存储管理器单例（`nnMain` `0x8b4334` 创建）。所有 Mount/Unmount/文件函数的第一个参数 `x0` 通常取自它 |
| `0xb1a8d720` | `InputManager*` | 输入管理器单例（`InternalMain` `0x8ac280` 写入）；含摇杆/选项数值与手柄触摸状态向量（`libddnx` `nx_menu_frame` 也读它） |
| `0xb1a8df38` | 资源句柄管理器单例（ResourceManager / HandlePool） | `InternalMain` `0x8aced0` 写入，紧邻 `g_ResourceManagerTunables`、`shared/resource_manager.setup`。`+0x68` 为句柄项数组（项步长 `0x120`，`+0x114` 句柄 ID/generation、`+0x118` 原子引用计数） |
| `0xb1a8d718` | 前端/界面流管理对象指针（`Darkest::Start` `0x8dacd8` 初始化） | FE 推进读档时会检查 `[ptr+0x208]` 非空并把 `byte[ptr+0x216]` 置 1 以驱动前端流程前进 |
| `0xb1a69458` | `CreateCampaignSystemsBeforeLoadingScreen` 创建的系统对象 | 大小 `0x2c0`（`0x8ee31c` 写入） |
| `[0xb19eb160]` | 视频播放器对象指针 | `as_end_game_sequence` / `as_play_pre/post_raid_video` 使用；状态切换离开旧 `cur ∈ {13,26,27}` 时销毁并清零 |

### 其它关键静态缓冲（直接读写在 BSS 里，不是指针槽）

- 全局 profile 目录名缓冲：`B + 0xb1a8ba41`（`char[128]`）。
- 覆盖子目录/备份标志：`0x27dcfa9`（`char[32]`）、`0x27dcfc9`（u8 force_subdir）、`0x27dcfca`（u8 auto_backup_fallback）。
- `SetNextState` 目标与当前 App 状态：`0xb1a8cde4`（u32 req）、`0xb1a8cde8`（u32 cur）。
- `post_load_next_state`（加载完去哪个状态）：`0xb1a8cddc`（u32）。
- 异步加载完成原子字节：`0xb1a8d028`（u8，用 acquire 语义读）。
