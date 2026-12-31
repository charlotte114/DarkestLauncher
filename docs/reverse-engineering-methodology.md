# 《Darkest Dungeon》移植版逆向方法论与工具链经验

这份文档总结本次对《Darkest Dungeon》Switch 移植版（Android 2.2.1/2.2.2 数据包）做逆向与动态验证的**方法论、工具实现、坑点与工程教训**，供后续维护者换引擎版本、做新功能或写探针时复用。具体的存档/状态机结论见：

- [存档直达、单档管理与引擎存档管线逆向笔记](save-direct-research.md)（实现方案 A 的架构与状态链）
- [存档格式、存储设备与移植层运行时参考](save-format-and-runtime-reference.md)（b101 格式、设备/版本表、Java 层参考）
- [副本侧栏逆向研究笔记](raid-sidebar-research.md)（副本/战斗对象模型与回调 Hook 的既有经验）

## 目录

- [一、搞清楚目标程序的组成](#一搞清楚目标程序的组成)
- [二、NSO 静态解析与交叉引用工具链](#二nso-静态解析与交叉引用工具链)
- [三、无符号二进制里快速找函数的技巧](#三无符号二进制里快速找函数的技巧)
- [四、动态内存分析（模拟器 + root）](#四动态内存分析模拟器--root)
- [五、在游戏进程 `:nx` 内执行 ARM64 代码](#五在游戏进程-nx-内执行-arm64-代码)
- [六、触摸、输入与游戏内 UI 自动化验证](#六触摸输入与游戏内-ui-自动化验证)
- [七、并行子 Agent 工作流与防 OOM 纪律](#七并行子-agent-工作流与防-oom-纪律)
- [八、构建、打包与模拟器安装坑](#八构建打包与模拟器安装坑)
- [九、逆向纪律清单（少走弯路）](#九逆向纪律清单少走弯路)

---

## 一、搞清楚目标程序的组成

这个“Android 版 Darkest Dungeon”不是原生重写的 Android 游戏，而是 **Switch 版 NSO 二进制跑在自制 Switch 移植层上**：

| 部件 | 位置 | 作用与逆向入口 |
| --- | --- | --- |
| 游戏本体代码 | 数据包 `exefs/main`（导入后在 `<externalFilesDir>/nx/exefs/main`） | ARM64 Switch NSO 可执行文件，18,524,796 字节。所有游戏逻辑、前端、Campaign、Raid、UI 都在这里 |
| Switch 移植/加载层 | `lib/arm64-v8a/libddnx.so`（ARM64 ELF，**保留动态导出符号与 `nx_*` 函数名**） | 加载 NSO 到内存、做 ELF/NSO 重定位、提供 HOS 系统调用与导入函数表（`nx_*` 函数）、管理窗口/EGL/触摸/存档目录/事务写盘 |
| 菜单/补丁注入层 | `libddport.so`（ARM64 ELF） | 静态字符串里能看到它改了暂停菜单项（如 `"menu: entry 9 named exit_campaign (was exit_game)"`），改菜单 action 编号时会导致静态看到的按钮 index 和运行时不同 |
| Java 层游戏代码 | `classes4.dex`（合并进启动器 APK 后叫 `classes4.dex`） | 包名 `ru.darkest.port.*`，**类名和方法名未混淆**（`NxActivity`、`MainActivity`、`Saves`、`Mods`、`NxManagers`、`Textures`、`RestartActivity`）；部分辅助类在 `io.avm.r7.*` 有混淆。用 `dexdump -d` 反汇编 |
| 启动器 | `moe.ddlauncher.*` | 跑在主进程；通过 `:nx` 里的 `NxPadProvider`（ContentProvider）和 JNI 库 `libdd_battle.so` 在游戏进程内执行代码 |

**游戏路径关键事实**：
- 移植层 `NxActivity.data()` 有个分支：APK 里数据文件 ≤1000 个时，改从 `<externalFilesDir>/nx/` 读数据包。所以打包时不用把 18MB `exefs/main` 塞进 APK，游戏仍然读数据包目录里的文件（改数据包里的 `exefs/main` 立即生效）。
- 存档最终路径：`<externalFilesDir>/nx/save/profile_0..2/`（即 `/sdcard/Android/data/<pkg>/files/nx/save/`），由 `libddnx.so` 把 Switch 的 `save:/` 设备挂到 `nx_save_dir` 实现。Java 层的旧路径 `saves/Darkest`（9 槽）只是老版/PC/iOS 迁移来源。

## 二、NSO 静态解析与交叉引用工具链

没有 Ghidra/IDA 也没关系：用 **Python + `capstone` + `sqlite3` + `llvm-objdump`** 完全能建起一套高效、低内存的 NSO 分析环境。样本 `exefs/main` 未 strip RTTI，且保留了海量 C++ `__func__` 日志和源文件路径字符串。

### 2.1 段映射与文件偏移换算（最容易犯的错）

NSO 段内存起始地址和文件起始地址**不一样**（对齐填充不同）：

| 段 | 文件起点 | 内存 RVA 起点 | 大小 | 正确公式 |
| --- | ---: | ---: | ---: | --- |
| `.text` | `0x108` | `0x0` | `0xe66f30` | `file = RVA + 0x108` |
| `.rodata` | `0xe67038` | `0xe67000` | `0x2a2a4c` | `file = RVA − 0xe67000 + 0xe67038` = `RVA + 0x38` |
| `.data` | `0x1109a84` | `0x110a000` | `0xa0ff8` | `file = RVA − 0x57c` |

- 千万不要对 rodata/data 套用 `file = RVA + 0x108`（会读到偏后 0xd0 或 0x57c 的字节）。
- 仓库里 `FeaturePatch.java` 的偏移是**文件偏移**；`battle_events.c` / 本文文档的地址是 **RVA**（`B + RVA` 为运行时地址）。跨文件引用时先确认基准。

### 2.2 定位 `MOD0` 与 `.dynamic` 导入/导出/重定位

1. NSO 在文件偏移 `0x108 + 4`（即内存 RVA `0x4`）存有一个 4 字节值 **`0xe6705c`**（MOD0 的 RVA）。`0x4` 的原始字节 `5c 70 e6 00` 就是 `0xe6705c`。
2. MOD0 结构：`magic "MOD0"` + 连续 `s32` 偏移，**所有偏移相对于 MOD0 自身 RVA（`0xe6705c`）计算**（`target_rva = MOD0_RVA + val`）：
   - `mod0[0] = 0x32e06c` → `.dynamic` 在 RVA **`0x11950c8`**（注意 `.dynamic` 开头前 8 字节在文件里还看到一个 `0x1195078` 的自指/邻接指针，用 `MOD0_RVA + mod0[0]` 刚好落在第一个 `d_tag = 1 (DT_NEEDED)` 的 16 字节 `Elf64_Dyn` 上，用 `tag ∈ {1,5,6,7,8...}` 对齐验证）。
   - 其余字段验证：`mod0[1] = 0x343fa4` → `BSS_START = 0xe6705c + 0x343fa4 = 0x11ab000`（页对齐，正好等于 `.data` 末尾）；`mod0[6]` → `0x110a000`（`INIT_ARRAY`）、`mod0[7]` → `0x119e000`（`FINI_ARRAY`）。
3. `.dynamic` 里关键 tag（Nintendo Nnmusl 沿用的标准 ELF tag 编号，**别凭记忆猜 tag 值**，列几个容易记混的）：
   - `5` (`DT_STRTAB`) = `0xe975b8`，`10` (`DT_STRSZ`) = `0x30db`（注意 `DT_STRSZ` 是 **10**，`11` 是 `DT_SYMENT`）
   - `6` (`DT_SYMTAB`) = `0xe95098`（`Elf64_Sym` 每项 24 字节：`<IBBHQQ` = `st_name, st_info, st_other, st_shndx, st_value, st_size`）
   - `7` (`DT_RELA`) = `0xe670a0`，`8` (`DT_RELASZ`) = `0x29838`
   - `23` (`DT_JMPREL`) = `0xe908d8`，**`2` (`DT_PLTRELSZ`) = `0x20d0`**（PLT 重定位大小在 tag `2` 不是 tag `21`！tag 21 `0x15` 是 `DT_PLTREL`/`DEBUG` 段，实际样本里 `0x15` 存的是 0；用 `DT_PLTRELSZ = tag 2` 解析出 350 个 PLT 导入重定位）
   - `0x6ffffef5` (`DT_GNU_HASH`) = `0xe95020`（用 GNU hash 的 bucket + chain 计算符号表条目数最准）
   - **`0x24` (36) = `DT_RELR`**（`0xe929a8`）、**`0x23` (35) = `DT_RELRSZ`**（`0x2678` 字节）、`0x25` (37) = `DT_RELRENT`（8 字节）。这是 LLVM/Nintendo 的紧凑相对重定位表。

### 2.3 三种重定位都要处理（少一个就翻车）

- **`R_AARCH64_RELATIVE`（`0x403`）**：值存在 `r_addend`，把 `r_addend` 写进镜像内存对应位置（RVA 空间 `load_bias = 0`）。覆盖大部分 `.data` 内指针。
- **`DT_RELR` 压缩相对重定位**：偏移指向的内存槽**在文件里本来就内联存着目标 RVA（addend）**，因为公式是 `*slot += load_bias`，静态分析令 `load_bias = 0` 时**直接读原文件字节就是正确 RVA**（不像 `RELATIVE` 文件里常是 0）。这也是在 rodata 直接 `raw.find(struct.pack('<Q', str_rva))` 有时能搜到指针表的原因。
- **`R_AARCH64_ABS64`（`0x101`）与 `GLOB_DAT`（`0x401`）——最容易漏的一类**：
  - `typeinfo` 结构体的第一个字段（指向 `std::type_info` 虚表）是通过 `R_AARCH64_ABS64` 重定位到**导入符号** `_ZTVN10__cxxabiv117__class_type_infoE` + `0x10` 加数！文件里该 qword 是 **0**，只应用 `RELATIVE` 的话 `typeinfo[0]` 全是 0。
  - 对 `ABS64`/`GLOB_DAT` 处理 `r_sym != 0` 的项：
    - 若符号在 NSO 内部有定义（`st_value != 0`），解析值为 `st_value + r_addend`（这是静态链接的 `typeinfo*`、字符串表指针等，精确）。
    - 若是导入符号（`st_value == 0`），函数指针可解析到 **PLT stub 地址**：扫描 `.text` 尾部 PLT 区（约最后 128KB）的 `adrp x16, page; ldr x17, [x16, #off]; br x17` 序列，如果 `page + off` 命中 `import_slots`（PLT GOT 槽），就把该 PLT stub 的地址记为 `import_plt[符号名]`，重定位写成 `import_plt[name] + r_addend`。数据类导入符号可写唯一非零哨兵（如 `0x200000000 + (r_sym << 12)`）以便识别非空指针。
  - 补全后我们解析出的 **typeinfo 从 18 个变成 5,647 个，vtable 从 4,064 个变成 4,626 个**——漏掉 `ABS64` 曾导致一半的虚表关联不上类名！

### 2.4 函数边界：`.eh_frame_hdr` 很强，但有 3 个坑

`.rodata` 里搜 4 字节签名 **`01 1b 03 3b`** 找到 `.eh_frame_hdr`：
- 第 8 字节偏移处 `u32` 是 `fde_count`；第 12 字节起是排序表，每项 8 字节：两个 `s32`（`initial_location` 和 `fde_pointer`）。
- **坑 1（偏差 +12 字节）**：第 3 字节编码 `0x3b` 是 `DW_EH_PE_datarel | DW_EH_PE_sdata4`，`datarel` 基准是 **`.eh_frame_hdr` 表结构起点（`hdr_rva`）**，不是表体起点（`hdr_rva + 12`）。如果写成 `table_base + offset` 会让所有函数起点整体**后移 12 字节**——后果是 `q.disasm(func_start)` 从 prologue 第 4 条指令开始反汇编，又在 12 字节后遇到下一个“假函数起点”戛然而止，只输出 3 行！（我们就被这个坑误导了半个多小时。）
- 正确计算：`start_rva = hdr_rva + i32(base_table + i*8)`，排序去重后得到约 **38,631 个函数入口**。
- **坑 2（冷块 / 分裂 FDE）**：`.eh_frame` 有时给同一函数内部的中间基本块也登记了 FDE 项（例如 `ProgressForwardInternal` 在 `0x94ea50` 是真入口，而 `0x94ea5c` 也在表里，是它的第 4 条 prologue 指令）。所以**函数真入口优先用虚表槽指针值、`bl` 调用目标地址交叉验证**，别盲信离目标地址最近的表项。
- **坑 3（按 `fs` 下标取 end）**：如果 `func_start` 不在 `func_starts` 列表里，用 `bisect_right(fs, fstart)` 找下一个大于它的表项当 `end`，不要盲目 `fs[idx+1]` 假定 `idx` 是它自己。

### 2.5 全量交叉引用（xrefs / calls）的正确做法

- ARM64 定长 4 字节指令，**解码时强制步进 4 字节**：不要对整段 `.text` 一次性 `md.disasm(text_bytes, 0, skipdata=True)` 后默认结果都是 4 字节对齐——字面量池或内联跳转表可能让 capstone 产出非 4 对齐的地址键。本实现直接 `for rva in range(0, TEXT_SIZE, 4): md.disasm(bytes[rva:rva+4], rva, count=1)`，错开的垃圾数据顶多解出一条无效或不同指令，地址键永远 4 字节对齐（全 `.text` 3,775,436 个槽，约 14~18 秒扫完）。
- 代码引用（xref）识别规则（覆盖 99% 的寻址）：
  - `adrp xN, #page`：记录 `adrp_reg[xN] = page`；
  - `add xD, xN, #imm`：若 `xN` 在 `adrp` 表里，`val = adrp[xN] + imm`，记一条 `xref(val, insn_rva)`，并把 `adrp[xD] = adrp[xN]`（保留页基址供后续 `add`）；
  - `ldr/str/ldp/stp/ldrb/... [xB, #off]`：若 `xB` 在 `adrp` 表里，记 `xref(adrp[xB] + off, insn_rva)`；若是 `ldr` 目标寄存器要清掉旧 `adrp` 值（被覆盖）；
  - `bl target` / `b target`：记 `xref(target, insn_rva)` 与调用关系；`b` 和 `ret` 清空 `adrp` 状态；遇到函数起点清空 `adrp` 状态（避免把上一个函数遗留的页地址传播进新函数）。
- **反汇编显示时按函数内做 `adrp`+`add` 常量传播**，在注释里实时标注 `; -> 0x... "字符串"` 或 `; [0x...] (*=...)`：阅读汇编效率提升 5 倍以上，不用人工去算每一句 `adrp`/`add`。

---

## 三、无符号二进制里快速找函数的技巧

### 3.1 日志调用锚点（这个样本最大的金矿）

引擎调用日志函数 **`0x8b39a0`** 的标准签名（内联展开在几乎每个函数里）：
```text
x0 = __func__（函数名字符串，如 "ProgressForwardInternal" / "SetupProfile" / "SetNextState"）
x1 = 源文件路径（如 "C:/BuildAgent/work/DD1_console/source_code/game/fe_flow/screen.fe_flow.cpp"、".../game/app/app.cpp"）
x2 = 源文件行号（w2，可用来看同一文件不同分支在源码里的先后顺序）
x3 = 日志格式串 / 消息字符串（有时就是一句完整描述，如 "ProgressForwardInternal States::SAVES"、"LoadingScreen::Instance().DoneLoading"、"CreateCampaignSystems"）
w4 / x4.. = 格式化参数
```
用法：
1. 搜源文件路径字符串（如 `game/app/app.cpp`）或独有日志句的 RVA → 用 `xrefs` 找到引用它的函数 → 该函数就是这个文件里的目标方法，函数里相邻的 `bl` 和成员偏移直接读。
2. 注意**字符串起始地址陷阱**：代码引用的常是完整串 `"ProgressForwardInternal States::START"`（RVA `0xe9b9db`）的**开头**，而不是子串 `"States::START"`（`0xe9b9f3`）的地址。直接对子串 RVA 查 `xrefs` 可能是 0，必须用 `raw.find` 找到以 `\0` 结尾的完整串起始 RVA 再查代码 xref；另外还要查数据段里指向它的 8 字节指针（虚表/跳转表/字符串名表，例如 `as_*` 状态名指针表在 `0x11488f0`）。

### 3.2 RTTI、虚表与 lambda 定位（不用符号表也能叫出名字）

- **RTTI `typeinfo` 与 vtable**（Itanium ABI）：
  - `typeinfo` 对象在 `.data`（`0x110a000..0x11ab000`），布局：`[0]` = `type_info` 虚表指针（`r--` 区外或导入），`[8]` = `name` 指针（指向 rodata 的 mangled 名字字符串，形如 `"12FrontEndFlow6Screen15FrontEndDisplay"`、`"N12FrontEndFlow6Screen15FrontEndDisplay8SaveSlotE"`、`"ZN...E3$_0"`），`[16]` = 基类 `typeinfo` 指针（单继承 `__si_class_type_info`）。
  - 扫 `.data` 中满足 `[+8]` 指向合法 mangled 字符串的位置记为 `typeinfo` 地址 `ti`。
  - 虚表：在 `.data` 找 `u64` 值等于某个 `ti` 的位置 `rva`；此处是 **`vp − 8`**（即 vtable 的 `typeinfo` 槽），`rva − 8`（`vp − 16`）处是 `offset_to_top`（通常为 0，多重继承时 >0），**地址点 `vp = rva + 8`**，`vp + 0` 起连续存放指向 `.text`（`0 < f < 0xe66f30`）的虚函数指针。
  - 判断虚表合法性：连续读 `vp + i*8` 的函数指针，直到值不落在 `(0, TEXT_SIZE)` 为止。虚表槽 `+0x00` 通常对应 C++ 对象 vptr 偏移 0 处的槽（析构/虚方法），与 `ldr x8, [x0]; ldr x8, [x8, #imm]; blr x8` 里的 `#imm` 直接对应。
- **找类成员函数（尤其是 UI 按钮回调 lambda）**：
  - C++ lambda 的 RTTI 名字（`q.ti_by_name` 里找包含 `FrontEndFlow` / `DrawSaveSlot` / `CampaignButton` 等子串的 typeinfo）能直接还原外层方法名（`llvm-cxxfilt -t` 处理 `ZN...` 或直接传给 `c++filt`）。
  - 每个 lambda 都有 `std::__1::__function::__func<Lambda, void()>` 的 vtable，里面 `fns` 除了析构/clone/`__target`/`__target_type` 外，就有一两个真正的 `operator()` 函数（或者转发 thunk）。
  - **`operator()` 与 thunk 的识别技巧**：
    - 很多槽位函数只有 4 条指令：`ldr x8, [x0, #8]; ldr w1, [x0, #0x10]; mov x0, x8; b <真实函数>`（thunk 把 `this` 从闭包加载出来、把捕获参数放进 `w1` 尾调真实函数）——顺着 `b` 跟过去即可。
    - `__target` 函数体内会引用 lambda 的 mangled 名字字符串（`add x9, x9, #off; -> "...DrawCampaignButtonE3$_0"`）做 `type_info` 比较，它紧邻在 `operator()` 代码块之后（16 字节对齐）。
    - 闭包布局：lambda 对象/vtable 闭包里 `[0]` 是 vptr（`vp`），`[8]` 通常是捕获的 `this`（`ldr x19, [x0, #8]`），`+0x10` 是捕获的整型参数（如槽号 `ldrsw`/`ldr w20, [x0, #0x10]`），`+0x14` 是额外捕获的 byte。想调一个独立 lambda 函数体，在栈上造一个 `struct { uint64_t vtable_or_pad; uint64_t this_ptr; uint32_t arg; ... }` 把地址传给函数即可（先反汇编确认它读哪几个偏移，别乱传！）。

### 3.3 反汇编 C++ 控制流的常见模式

- **Switch 跳转表**：`cmp w8, #N; b.hi default; ... ldrh w11, [table, x8, lsl #1]; adr x10, base; add x10, x10, x11, lsl #2; br x10`。从 rodata 读 `u16` 表项计算 `base + u16*4`。
  - **跳转表索引 ≠ 状态值**（多个 case 合并、编译器前置归一化）：例如 `ProgressForwardInternal` 在 switch 前有 `if ([0xb1a8cf0b]==0 && (w8|8)==9) w8++` 和 `if ([0xb1a8bd89]==1 && w8==6) w8=8`。算 case 对应关系必须先模拟前置归一化，再看 case 块内**写入状态字段的具体数值**。
  - **不要信日志字符串判断状态编号**：编译器/程序员复用了字符串，case 2 日志打印的却是 `"States::SPLASH1"`。以实际写入 `+0x1ba8`/`+0x1bd0` 的值和分支流向为准。
- **区间测试位运算小技巧**：看到 `sub w8, w8, #5; cmn w8, #5; b.hi`（或 `add w8, w8, #X; cmp w8, #Y; b.lo/b.hi`）是编译器对“`x` 是否落在某连续区间”的优化（例如 `x ∈ [1,4]` 会变换成 `(unsigned)(x - 5) ...` 进位测试，或用掩码 `1 << x` + `tst` 测试位集合如 `0xe1` = 位 0/5/6/7）。还原成数学区间/集合再读逻辑。

### 3.4 符号还原（demangle）的正确姿势

- **RTTI typeinfo 名字（如 `12FooE`、`N...E`、`ZN...E3$_0`）是「类型名」编码，不是 `_Z` 函数符号**：要用 **`c++filt -t` 或 `llvm-cxxfilt -t`**！给 `N...` 乱加 `_Z` 前缀会还原出错误名字。
- **批量调用 `llvm-cxxfilt` 的行对齐陷阱（我们真实踩过）**：如果把一批候选字符串里“看似不需要 demangle”的跳过、其余传给 `llvm-cxxfilt`，然后拿输出 `splitlines()` 跟**过滤前**的列表 `zip`，输出少一行就会导致后面所有名字整体错位（4000 个 vtable 名字串位，把 `FrontEndDisplay` 的方法标成 `exprtk` 函数名）！
  - 正确做法：要么**逐条** `llvm-cxxfilt -t <name>`（只针对几十上百个目标，很快），要么给**每个**输入都映射一个必然产生输出的 `c++filt -t` 查询并严格 1:1 校验 `len(outs) == len(inputs)`；存进 SQLite `demangle(name, result)` 缓存，不要每次 import 起几千个子进程。
  - 标签只是辅助，**任何通过标签得出的偏移/函数都必须用指令和地址数值再核对一次**（虚表槽地址 `vp + off` 和函数地址本身不会错）。

---

## 四、动态内存分析（模拟器 + root）

### 4.1 环境识别：x86_64 模拟器跑 ARM64 NSO（Berberis native bridge）

- 当前模拟器：`emulator-5554`（AVD `SidebarA35`），Android 15，`userdebug` 构建，`adb shell` 直接是 `uid=0(root)`（`su` 命令语法是 toybox `su 0 <cmd>`，**不支持 `su -c`**，用了 `su -c` 会报 `su: invalid uid/gid '-c'`）。也可以用 `su 0 sh -c '...'` 或直接 `adb -s emulator-5554 shell "su 0 ..."`。
- CPU ABI：`ro.product.cpu.abilist = x86_64,arm64-v8a`（只有 `arm64` 一套原生库目录，装包时必须 `--abi arm64-v8a`，否则包管理器选 `x86_64` 不释放 `libddnx.so`）。
- 进程 `:nx`（`com.darkestdungeon.launcher:nx`）里运行的是 `app_process64`（x86_64 Java 层）+ 经 **Berberis**（logcat 里 `I/berberis: Initialized Berberis (aarch64), version 0.2.3`）翻译的 ARM64 `.so` 与 NSO 代码：
  - `maps` 里看到大量 `r-xs /memfd:exec (deleted)`（翻译后的 x86_64 机器码 JIT 缓存）和 `/memfd:main (deleted)`。
  - NSO 内存映射在 `[0x798c...]` 这段区域：`B` 是一段 **`r--p`、大小 `0x110a000`**、起始字节为 `01 00 00 00 5c 70 e6 00 90 70 e6 00` 的匿名映射（`text+rodata` 合并只读区），紧接着 `B + 0x110a000` 是 `rw-p` 数据段。
  - 关键：**ARM64 指针空间与我们的进程空间是同一套地址**。在 `:nx` 进程里编译加载一个 ARM64 `.so`（`libdd_battle.so`），里面直接调函数指针 `(B + 0x94ea50)` 会被 native bridge 正常翻译执行——仓库 `battle_events.c` 和本次 `direct_save.c` 都是这么干的，实测完全可行。
  - 从外部（root x86_64 工具）读到的指针值也是这些地址；个别 C++ 对象指针高 16 位可能有标记（PAC/MTE 或移植层标记），解引用外部指针前用 `& 0x0000ffffffffffff` 掩掉高位并判 `0x700000000000` 量级区间（具体掩码以实测指针为准，参考 `raid-sidebar-research.md` 的 48 位低地址掩码）。

### 4.2 外部只读内存工具 `memtool`（安全、不暂停目标进程）

自己写一个 200 行的静态 x86_64 C 程序推到 `/data/local/tmp/memtool`（NDK `x86_64-linux-android21-clang -O2 -static`），用 **`syscall(SYS_process_vm_readv / SYS_process_vm_writev)`**（注意 NDK API 21 头文件里没声明 `process_vm_readv`，直接走 `syscall` 并 include `<sys/syscall.h>`）：
- `read <pid> <addr_hex> <len_hex>`：输出原始字节（外部 `process_vm_readv` 读未映射地址返回 `-1/EIO` 或短读，**绝不会让被读取的目标进程崩溃**，也比进程内乱扫安全得多）。
- `write <pid> <addr_hex> <hexbytes>`：直接改目标进程内存（验证假设时非常高效，比如写状态看状态机反应）。
- `scan <pid> <start_hex> <end_hex> <hexpattern>`：按 4MB 分块读内存搜字节签名，秒级扫几 GB。
- 进程内 `/proc/self/mem` 在 `untrusted_app` 下常因 SELinux 报 `EACCES`（`raid-sidebar-research.md` 已记录），所以外部 root 读优先用 `process_vm_readv`；进程内自己读自己可直接指针读（但要确保地址已映射、避免并发 `munmap`）。
- 想单次批量跑多次小读（避免每个字段 fork 一次 `adb exec-out` 的开销）：读 16~64KB 大块一次拉回 Python 本地切片解析，而不是每个字段发一次 adb。`adb shell` 默认权限读 `/data/data/<pkg>` 受限，统一用 `su 0` 读外部存储/进程 mem。

### 4.3 在活进程里找 C++ 对象与全局槽

1. 先用已知虚表地址点在匿名可写堆区（`[anon:scudo:primary]` / `[anon:scudo:secondary]` / 无路径 `rw-p`，跳过 `dalvik`）搜 `u64 == B + vtable_vp` 找候选实例。
2. 用对象内部独有特征验证候选（例如 `FrontEndDisplay`：`+0x1418` 数组指针非空且前 3 项 `+0x00` 字符串依次是 `"profile_0"`, `"profile_1"`, `"profile_2"`）——三重验证后 100% 确定就是它。
3. 想找出**谁的全局变量保存了这个实例指针**：在静态数据段/BSS（`B+0x110a000..`）和堆对象里搜 `u64 == 实例地址` 的反指指针，然后**反查代码里往这个全局槽写的 `str` 指令**（确认是类实例字段还是临时 `std::function` 闭包捕获）。例如 `FE` 在闭包里有很多副本，但真正的单例槽是固定的 **`[B + 0xb1a74e10]`**。
4. 找到全局槽后，以后**只读全局槽**，永远不要再每次扫堆（防止堆并发 `munmap` 崩溃，也节省大量时间）。

## 五、在游戏进程 `:nx` 内执行 ARM64 代码

### 5.1 注入与加载通道（免 ptrace、免改游戏包）

仓库本身已经提供了完美的 `:nx` 内代码执行基础设施，直接复用：
1. **`libdd_battle.so`（ARM64 `.so`）**：由启动器的 `ndkBuild`（`app/src/main/jni/Android.mk`）自动编译成 `arm64-v8a` 并打进 APK 的 `lib/arm64-v8a/libdd_battle.so`。往 `LOCAL_SRC_FILES` 里加新的 `.c` 文件（如 `direct_save.c`），`LOCAL_LDLIBS` 加 `-ldl -llog` 即可。编译标志是 `-std=c11 -Wall -Wextra -Werror -fvisibility=hidden`（**所有警告都是错误**，未用静态函数/变量会报错；JNI 函数用 `JNIEXPORT` 宏保证默认可见性）。
2. **`NxPadProvider`（`:nx` 进程的 ContentProvider）**：声明在 `AndroidManifest.xml` 的 `android:process=":nx"`，`onCreate` 在游戏进程启动时自动运行，且注册了 `Application.ActivityLifecycleCallbacks` 能拿到 `NxActivity` 实例和生命周期。在这里调 `System.loadLibrary("dd_battle")` 调 JNI，代码就直接在 `:nx` 内执行了。
3. **外部触发通道**：通过 `adb shell content call --uri content://<pkg>.nxpad --method <方法名> --extra ...` 可以从电脑随时触发 `NxPadProvider.call(method, arg, extras)`。给它加调试方法（如 `"direct"`、`"touch"`）后，在终端就能让 `:nx` 执行动作并立即拿 `Bundle` 返回值。注意 `NxPadProvider` 的 `exported="false"`，只有同 uid 或 shell/root 能调，安全。

### 5.2 NSO Hook 的安全模式（不碰代码页）

- **只换数据段指针槽（原子 CAS）**：
  - 虚表槽：确认虚表位于 `rw-p` 数据段（如 `FrontEndDisplay` 主虚表 `B + 0x114b4a0` 在 `[0x110a000, 0x11ab000)`，而很多 `.rodata` 里的类虚表也是链接时重定位后在 `.data.rel.ro`——动手前**务必查 `/proc/self/maps` 确认该槽所在页的权限包含 `w`**！）。
  - 导入 GOT 槽：如 `eglSwapBuffers` GOT 槽 `B + 0x119d550`（所有 `egl*` GOT 槽连续在 `0x119d4e8..0x119d550`）。`battle_events.c` 的 `FORMAT_SLOT = 0x119d068`（`vsnprintf` 导入）也是 GOT 槽。
  - 替换方式用 `__atomic_compare_exchange_n(&slot, &expected, hook, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)`，先校验 `*slot == expected_original` 再换；卸载时反过来 CAS `hook -> original`，**只有当前值仍是自己写的 hook 才还原**，绝不粗暴覆盖别人后来改的槽。
- **不在 hook 里调 Java / 分配大量内存 / 阻塞等锁**：如果在游戏主线程 hook 里干活，做完后立即返回；跨线程通知用 `eventfd` + 原子版本号（`battle_events.c` 的模式），或用 volatile 标志位让 Java 轮询线程消费（本项目的直达自动点屏就是让 Java 120ms 轮询读原生静态状态，游戏主线程完全不跨 JNI 调 Java）。
- **原版函数指针要一直留着，卸载时别置 NULL**：如果 A 线程已经进了你的 hook 函数正在准备读 `orig` 指针，B 线程卸载时把 `orig` 置 NULL 会崩。保持 `orig_*` 在进程生命周期内有效（NSO 和 `libddnx.so` 都不卸载），卸载只做槽位指针 CAS 还原即可。
- **严格指纹校验再挂钩**：安装前校验至少包括（1）NSO 长度与代码段 SHA-256（若允许走 `FeaturePatch`/`WidePatch` 已知补丁组合，像 `FeaturePatch.supportsBattle` 那样在内存副本中还原已知补丁再核 SHA）；（2）关键虚表槽值 == `B + 预期RVA`；（3）若干关键调用目标函数的**首条指令 4 字节编码**与预期一致；（4）字符串表某槽指向预期字符串。任何一项不符直接拒绝挂钩返回错误码，上层回退到普通手动流程。
- **调用 NSO 函数的线程约束**：操作 UI、Tween、状态机、`MountDevice` 的函数**必须在游戏主线程调**（`MountDevice` `0x6f9a70` 在主线程自旋等待时会泵主线程存储队列任务 `0x6f8bf0`，放别的线程可能死锁）。挂在 `FrontEndDisplay` 的 `Update` 虚槽或 `RaidDisplay::Update` 里执行就能保证在游戏主线程。
- **别跳到非函数入口的中段地址**：C++ 编译器把一个函数的不同分支内联拼接后，函数中段标签依赖外层栈帧布局（`sp` 偏移、`x19/x20` 已被外层设置）和 callee-saved 寄存器状态，外部 `blr` 跳进去轻则栈帧损坏，重则直接 SIGSEGV。要么调真正的函数起点，要么把它的指令序列在你自己的 C 函数里重新实现一遍（逻辑内联复现），要么用官方上层状态切换接口。

## 六、触摸、输入与游戏内 UI 自动化验证

自动化点击这个游戏的界面，**有四套完全不同的窗口/输入系统混在一起**，踩一遍就全明白了：

1. **游戏 OpenGL 画布内元素**（标题按钮、存档信封、副本/小镇按钮、自定义面板勾选框）：
   - 走游戏层触摸：`ru.darkest.port.NxActivity` 的 `private static native nxTouch(int count, float[] xy)`。
   - **`count` 不是 Android action 码！** 逆向 `NxActivity.touch(View, MotionEvent)` 字节码可知：它把多指按下的指针逐个填进 `touchXy` 数组（最多 4 指，`xy[2*i], xy[2*i+1]`），`count` 是**当前在屏幕上的手指数量**（按下传 `1`、抬起传 `0`）。抬起时原生层不读数组。
   - 坐标范围是 **`0 .. LAYER_W` 和 `0 .. LAYER_H`**（逻辑层坐标，如 `1920x1080`），转换公式来自 `NxActivity.touch`：`x_layer = ev.getX(i) * (LAYER_W / view.width)`。`nxTouch` 内部会 `min(LAYER_W-1, max(0, x))` 并加 `clock_gettime` 时间戳、锁 mutex 更新触摸状态。
   - **按下持续时间要够**：游戏是每帧轮询触摸状态的，`down` 后立刻 `up`（间隔几毫秒）可能一帧都没采到按下就被清掉。推荐 `down` → 延时 **110~150ms** → `up`（我们的 `DirectSave` 和 `NxPadProvider` `"touch"` 调试入口就是这么做的，对勾选框实测 100% 生效）。
2. **Android 原生弹窗与输入法**（起名对话框 `EditText` + `CANCEL`/`OK`、原生键盘）：
   - `NxActivity` 起名用的是 **Java 原生 `AlertDialog` + `EditText`**（`NxActivity.keyboard` 相关），屏幕上是普通 Android 控件窗口。
   - **这里 `nxTouch` 完全无效**（它不经过 Android View 触摸分发）！要用 `adb shell input tap <物理窗口X> <物理窗口Y>`、`uiautomator` 文本匹配（原生 Dialog 的 `OK`/`CANCEL` 按钮文本可直接匹配，注意 `textAllCaps` 显示的 `DONE` 在 XML 里可能是 `Done`）或 `input text`/`input keyevent KEYCODE_DEL` 输入文本。
   - 怎么一眼区分是游戏画布按钮还是 Android 原生弹窗：看字体——Roboto/系统字体、Material 灰色圆角卡片就是 Android Dialog；像素/哥特风手绘字就是游戏画布。
3. **为什么 `adb shell input tap` 在游戏画布上经常“点不准”或没反应**：
   - 屏幕物理旋转：模拟器 `wm size` 报 `1344x2992`（竖屏物理），游戏横屏运行时窗口是 `2992x1344`，截图也是 `2992x1344`。
   - **游戏 LayerView 在窗口里有黑边偏移**：`libddnx` 的 logcat（tag `dd`）会打印精确的窗口和 View 矩形，例如：
     `view 2389x1344 at 301,0, layer 1920x1080`（或系统栏显示时的 `view 2261x1272 at 365,0`）。
     转换任意截图缩略图 `(tx, ty)`（缩略图宽 `W_thumb`）到 `nxTouch` 所需的逻辑层坐标：
     - 先把缩略图坐标还原成**窗口物理像素**：`wx = tx / W_thumb * windowW`，`wy = ty / H_thumb * windowH`；
     - 再映射到游戏 LayerView 比例：逻辑层坐标 `x = (wx - viewLeft) / viewWidth * LAYER_W`，`y = (wy - viewTop) / viewHeight * LAYER_H`。
   - **View 矩形会随系统栏隐藏改变**：每次点击前从 `logcat -d -s dd | grep "view "` 最后一行重新解析 `view WxH at L,T`，不要用几分钟前的缓存值（我们曾因系统栏收起后 `2261` 变 `2389` 把按钮点偏了 68 像素）。
   - `input tap` 按下时间太短，对画布内小按钮容易漏采；用 `input swipe x y x y 120` 按住 120ms 更稳（但对 Android Dialog 仍用普通 `input tap`）。
4. **手柄按钮通道**：`NxPadProvider` 的 `down`/`up`/`axes` 方法调 `NxActivity.nxPad(on, buttons, lx, ly, rx, ry, vendor)`。注意按钮位掩码来自移植层 `NxActivity.button()`（`NxPad.kt` 注释给了映射：A=1 等），移植层或菜单补丁可能把某些位映射到方向/确认（实测 `b=1` 触发了 B 键图标显示和列表滚动）——用触控 `nxTouch` 按坐标点往往比模拟手柄方向键更直接。

### 用录屏抽帧证明“画面真的没出现某页面”

**只看状态变量会骗你**（我们实测过 `+0x1ba8` 已经是 `8 (SAVES)`，截图却还在标题页，因为 tween/alpha/子面板可见性还没切；也见过状态马上切走但截图恰好在动画中途）。
验证“跳过某页面”的正确姿势：
1. 点击前启动 `adb shell screenrecord --time-limit 15 /sdcard/test.mp4`（后台 `Popen`）。
2. 点击目标按钮，同时在外部用 `process_vm_readv` 每 60~100ms 采样 `B+0xb1a8cde4`（req）与 `cde8`（cur）记录精确 App 状态切换链，在游戏进程内用 native 日志（`__android_log_print`）记录精确到毫秒的跳转点（避免 adb 轮询抖动漏掉只持续 20ms 的中间状态！实测 `24` 只活了 20ms，外部 60ms 轮询只能看到它在原生日志里的时间戳）。
3. `ffmpeg -i test.mp4 -vf "fps=2,scale=480:-1"` 抽帧拼成带时间戳的 contact sheet 图，直接肉眼审阅中间每一帧。

## 七、并行子 Agent 工作流与防 OOM 纪律

这次任务采用了**“4 个并行静态子 agent + 主 agent 单线动态分析”**，效果好、速度快（20~40 分钟内出了 4 份总计约 2500 行的高质量逆向报告），但中间因内存爆炸把子进程和 `pi` 主进程都带崩过一次。这部分经验非常值得沉淀：

### 分工原则（减少冲突与干扰）
- **纯静态任务适合高度并行**：每个子 agent 负责一个边界清晰的子系统（例如：前端状态机、存档/Campaign 加载管线、App 全局状态机与移植入口、SaveSlot 结构与存档文件/Java 管理类）。它们的读文件、跑 Python 反汇编互不干扰。
- **动态实验必须单线**：模拟器只有一台、游戏进程只有一个，内存读写、`input`/点击、启停游戏如果多人同时干会互相覆盖状态、污染实验结果。因此约定子 agent **严禁 `adb`、严禁碰模拟器进程、严禁修改共享脚本**，所有动态实验由主 agent 单线串行执行。
- **共享上下文文件 + 明确地址约定**：主 agent 先花 10 分钟把基础工具（NSO 段映射、重定位、RTTI/vtable、函数边界、xref 数据库）建好，并写一份 `AGENTS.md` 说明**地址基准（RVA vs 文件偏移）、已知锚点、API 用法、禁止事项**。子 agent 起手不用各自重造轮子，也不会因算错偏移白费力气。
- **要求子 agent 边分析边写报告（增量落盘）**：不要让他们憋到最后一次性输出——上下文被压缩或进程意外中断时，中间成果会全丢。让他们每确认一块就把表格追加/写入 `/tmp/.../reports/<任务>.md`，返回消息再给精炼总结。

### OOM 崩溃的完整复盘与预防（重要教训）
- **事故经过**：第一版 `q.py` 每次 `import q` 都会：
  1. `pickle.load` 一个 115MB 的文件，在内存里构造 **377 万条 `(addr, (mnemonic, op_str))` 字典 + 40 万条 xref 列表**（Python 对象开销放大 10~20 倍，单进程 RSS 好几个 GB）；
  2. 在 import 阶段对每个 typeinfo 名字**单独 spawn 一个 `llvm-cxxfilt` 子进程**（四千多次进程创建），外加一个 **5642 × 4064 ≈ 2300 万次**的内层循环找 lambda 虚表。
  单进程启动 import 就要 20 多秒、数 GB 内存。4 个子 agent 各自并行跑了几十个 Python 脚本（峰值几十个解释器同时驻留），加上本机基础内存已占用 **19GB**（模拟器 5.4G + Gradle 2.6G + Kotlin daemon 2.3G + Firefox 2.4G + 微信等）、4GB swap 几乎全满，直接触发内核 OOM：**`pi` 主进程被干掉，4 个 async runner 收到 SIGTERM 连带全灭**（表现像“用户按了 Esc”，所有未落盘的思考全丢）。
- **根治后的架构（强烈建议复用）**：
  - 把交叉引用、调用关系、符号还原缓存**全部放进 SQLite 文件**（`xrefs.db`：`xrefs(target, src)` 带 `target` 索引、`calls(caller, callee)` 双向索引、`demangle(name TEXT PRIMARY KEY, dem TEXT)`），用薄封装类提供 `.get(key)` 字典式接口，**按需查几行**，绝不一次性反序列化进内存。
  - 取消全量 `insn_map` 字典——单条指令反汇编按需用 capstone 对 4 字节 `md.disasm(raw4, rva, count=1)`，微秒级完成。`q.disasm(func_start)` 直接按字节切片线性解码函数区间。
  - 静态元数据（`vtables`、`ti_by_name`、`labels`）只存小 pickle（约 4MB），符号还原在构建缓存时**一次性批量算好存进 SQLite**。
  - 重构后**每次 `import q` 耗时 0.07~0.14 秒，峰值 RSS 约 68~84MB**（原来数 GB，缩小了 50 倍），重建索引脚本本身也控制在 100MB 内（`xr_batch` 每 5 万条 flush 一次进 SQLite）。
- **子进程硬性内存护栏**：所有子 agent 指令里要求运行 Python 前加 **`ulimit -v 3145728`**（限制单进程虚拟地址空间 3GB），即使再写出无限分配列表的脚本也是它自己报 `MemoryError` 退出，绝不会拖垮整台机器和 `pi` 主进程。
- **模型与思考预算**：给子 agent 指定与主 agent 同款的模型并带上 `:max` 思考后缀（如 `magpie/kimi/k3.2-flash:max`，后缀语法来自 `pi-subagents` 文档）。同时注意 `max` 思考每轮耗时较长、上下文增长快（本次子 agent 跑到 50~120 轮、上下文 40~70 万 token），应在拿到核心结论后**及时 steer 让它们收尾写报告结束**，防止上下文过长陷入过度细化分支。中途催促用 `subagent_steer`，结束与否用 `subagent_status` 和报告文件大小/修改时间判断，不要高频空轮询。

## 八、构建、打包与模拟器安装坑

1. **只跑 `./gradlew :app:assembleRelease` 产出的只是启动器壳 APK**（缺 `classes4.dex` 游戏层、`libddnx.so` 等运行时），必须跑 `python3 tools/pack.py --no-build --from <带运行时的.apk> --unsigned --require-enhancements` 合入 9 个运行时条目。
2. `pack.py` 的宽屏/帧率补丁（`wide_runtime` / `frame_runtime`）是**按 SHA-256 指纹幂等**的（已补丁过的哈希直接原样返回），所以运行时来源可以直接传当前模拟器里 pull 下来的已安装 APK（`/tmp/installed.apk`），不会重复打补丁或丢增强特性（`assets/wide-runtime` 等标记会正确重写）。
3. 签名：本机没有 `keystore.properties`，但模拟器上之前装的是 `~/.android/debug.keystore`（alias `androiddebugkey`，密码 `android`）签的包。用 `apksigner sign --ks ~/.android/debug.keystore ...` 签名后可以直接 `adb install -r` **覆盖安装保留数据和存档**（不用卸载，否则存档全丢）。
4. **安装必加参数（在 x86_64 模拟器上实测血的教训）**：
   - **`--abi arm64-v8a`**：启动器依赖的 `libzstd-jni` 和 `androidx.graphics` 自带 `lib/x86_64/*.so`，导致 APK 里有 x86_64 库目录。如果不指定 `--abi arm64-v8a`，PackageManager 可能把 `primaryCpuAbi` 设为 `x86_64`，只创建 `lib/x86_64` 目录而不释放 `arm64` 的 `libddnx.so` → 启动游戏 `UnsatisfiedLinkError: dlopen failed: library "libddnx.so" not found`。
   - **`--no-incremental`**：模拟器增量安装（Incremental Install）有时更新原生库目录异常（也漏 `libddnx.so`）。命令固定写 `adb -s emulator-5554 install -r --no-incremental --abi arm64-v8a test.apk`。
5. **数据包文件属主问题**：如果用 root（`su 0`）往 `/sdcard/Android/data/<pkg>/files/nx/` 里拷贝/移动过文件（比如从电脑推入数据包），文件会变成 `root:ext_data_rw` 且权限 `2770`/`0660`。虽然已授予 `MANAGE_EXTERNAL_STORAGE` appops，但已运行的 App 进程 supplementary groups 里可能还没有 `ext_data_rw`（gid `1078`），结果 App 的 `File(...).isFile` 返回 `false`，启动器误报“数据包未导入”！
   - 解决：`chown -R <app_uid>:1078 .../files/nx`（用 `dumpsys package` 或 `ls -ln` 查 `u0_a209` 对应的数字 uid `10209`），`chmod -R u+rwX,go+rX`，再重启启动器进程。
6. **模拟器上首次打开启动器**可能弹首次免费提醒（`FirstRunNotice`）和没开存储权限（`MANAGE_EXTERNAL_STORAGE`）：用 `appops set <pkg> MANAGE_EXTERNAL_STORAGE allow` 授权，并 `am force-stop` 重启启动器使其生效；弹窗用 `uiautomator dump` 读真实 `bounds` 点击（比手算缩放坐标准）。
7. **Git/Gradle 小坑**：
   - 改测试环境变量（如 `DD_TEST_MAIN`）不会触发 Gradle 单测任务重跑（`UP-TO-DATE`），跑引擎测试前 `touch` 一下对应测试 `.kt` 文件或加 `--rerun-tasks`。
   - `app/src/test` 的纯 JVM 单测不能碰 `Environment.getExternalStorageDirectory()` 等 Android 静态方法（没 Robolectric 会报错）——把目录计算做成可传参（如 `normalizeSlotZip(src, slot, workDir)`），便于用 `TemporaryFolder` 写干净的单测。

## 九、逆向纪律清单（少走弯路）

1. **先固定样本哈希，再谈偏移**：SHA-256 不同，任何偏移都不能直接套。所有硬编码地址写进代码时必须配运行时指令字/虚表/字符串指纹校验。
2. **静态推断必须找反例、做动态交叉验证**：不要看到一个字段存了 `6` 就断定它是某状态——先找别的函数改它、找谁读它、在不同画面下采样看它变不变。
3. **区分“游标/请求状态”和“画面实际显示状态”**：前端的 `cur`/`target`/`+0x140b` fade 锁/alpha tween 分开读；UI 显不显示由多个字段和子控件状态共同决定，验证结果一律以画面（截图/录屏）为准。
4. **区分“函数内部寄存器别名”**：反汇编里 `x19` 在不同函数里指向不同对象（有的是 `FE`，有的是 `SaveSlot*`，有的是 `App*`）。**永远根据函数入口 `mov x19, x0` 后调用方传的 `x0` 和虚表/vtable 偏移确定 `this` 类型**，不要跨函数套用成员偏移。例如 `ProgressForwardInternal` 里的 `x19` 是 `FrontEndDisplay*`（所以 `+0x1a94` 是 FE 的选槽字段），而 `SetupProfile` 里的 `x19` 是 `SaveSlot*`（`+0x1a94` 就不属于它了——之前确实有人误把 `SaveSlot` 里的 `0x145` 和 FE 字段搞混）。
5. **同名/相似名指针别张冠李戴**：本文样本里 `FE+0x350` 是启用 MOD 向量、`FE+0x790` 是 DLC 向量（两者元素都恰好 `0xc0` 字节、都像字符串结构）；`0xb1a8d710` 是 `TownDisplay*`、`0xb1a69448` 才是 `LoadingScreen*`；`0xb1a23990` 是副本根 `Raid*` 而非 `Campaign*`，`Campaign::g_pCurrent` 在 `0xb18ebd18`。每个全局槽都要找写入点和日志断言双重确认。
6. **实验前必备份，写内存先算安全边界**：动存档前在模拟器上留一份完整快照（`cp -a save save_backup`）；对目标内存只改验证过的 1~4 字节字段，严禁跨函数乱改栈指针或未对齐大块内存；所有可写修改都在游戏关闭或确认的安全状态下做。
7. **工程代码里不写一次性“调试毒代码”**：临时加的探针/实验脚本放 `/tmp` 或明确的 `tools/research` 临时目录，提交仓库的代码必须是带指纹保护、有超时、有回退、带单元测试和文档的正式实现；不把游戏本体、APK 数据包、用户存档提交进仓库（仓库硬规则）。
