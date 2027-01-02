# Darkest 启动器 · Darkest Launcher

给 Android 版《Darkest Dungeon》（移植版 2.2.1）做的启动器 / mod 管理器：
创意工坊下载、mod 开关、存档备份、游戏内设置，全在一处，不用连电脑。

仓库：<https://github.com/charlotte114/DarkestLauncher>

> 仓库里**不含任何游戏本体文件**（数据包、dex、so、贴图、本地化），只包含启动器自身源码。
> 游戏本体需要从你自己的游戏副本里导入，本仓库不提供也不分发。

整体配色取自初音未来的蓝绿系（`#39C5BB` / `#00A0B8`），界面里不出现红色。

- [使用教程](USAGE.md) —— 从安装、导入数据包到下载 mod 的完整步骤
- [更新日志](CHANGELOG.md) —— 各版本改动
- **逆向研究文档（面向维护者）**：[副本侧栏](docs/raid-sidebar-research.md) · [存档直达与单档管理](docs/save-direct-research.md) · [存档格式、存储设备与移植层运行时参考](docs/save-format-and-runtime-reference.md) · [逆向方法论与工具链经验](docs/reverse-engineering-methodology.md)

## 功能

- **创意工坊**：直连 Steam CM，**公开条目免登录 / 免 API Key 即可搜索下载**；支持搜索 /
  排序（热门、最新、更新、订阅数）/ 时间范围 / 分页，下载后自动解包到
  `Android/media/com.darkestdungeon.launcher/mods/`，支持订阅、检查更新、一键全更
- **底部胶囊导航**：底部导航栏在「存档」「MOD 库」「创意工坊」三个一级页之间直接切换，切换后保留各页滚动位置；三个一级页均采用带 slogan 的折叠大标题。返回键依次清空搜索、回到「存档」页。
- **MOD 库与分组** 常驻胶囊搜索框，支持右下角「导入 MOD」悬浮按钮导入 ZIP，右上角 ⋮ 里提供分组管理与 MOD 备份。所有分组按自定义先后顺序列在同一个列表里，「未分组」固定最后；一个 MOD 只属于一个分组，点「排序」可调组间顺序和组内 MOD 顺序。新建存档默认按这套库内分组顺序展示并作为默认 MOD 加载顺序；点「＋」或多选后点「添加到存档」，即可指定已有存档或新档。已有存档保留各自的 MOD 优先级。
- **存档** 首页顶部是最近游玩存档的「上次游玩」主卡和其余槽位的圆角卡片（窄屏或大字体自动切单列），展示战役进度、MOD 和 DLC 数量。点卡片进配置页调整该档 MOD 开关与 DLC；MOD 多时进「排序」模式，可拖右侧手柄微调，或点序号直接输入目标位置、一键置顶/置底。点「进入游戏」直接续玩。新档可以预先选好难度、名称、DLC 和 MOD。游戏内选择 Save and Exit 会保存并返回启动器。
- **单档备份管理** 每个存档的备份都在该存档自己的配置页里管理（或从卡片 ⋮ 进入）：支持按游戏周自动备份、单档手动备份与还原，以及 ZIP 导入和导出，不混排全局「全部存档」视图。单档备份包含该档的 `backup/` 子目录。覆盖或清空前会自动备份。
- **游戏内设置**：直接改 `persist.options.json` —— 分辨率、帧率、模糊、Gamma、五路音量、语言、
  字幕、玩法开关；写入前自动备份，可一键还原
- **游戏内增强**：全屏适配、目标帧率、抗锯齿与超分辨率、MOD 贴图增强（按需扩容 / ASTC 6×6 /
  手动保底容量）、虚拟手柄、跳过开屏、字体大小，统一放在「游戏内设置 → 启动器增强」等卡片中。
- **副本操作（实验）** 默认在战斗右侧显示技能轮盘，可切换到左侧、经典双侧栏或关闭。探索时靠近门或奇物，队首英雄上方会出现可单独开关的交互按钮。两项功能均支持普通和全屏画面，开启虚拟手柄时自动隐藏。详见[使用教程](USAGE.md#六游戏内设置)。
- **其它**：Steam 账号登录、运行日志（启动器 + 游戏）、数据包导入 / 删除 / 自动检查、
  免重启刷新

## 包名说明

`applicationId` 是 `com.darkestdungeon.launcher`，可以和原版游戏同时安装、互不覆盖。
`versionName` 保持 `2.2.1`，与内置的游戏运行时一致，避免第三方工具误判版本。
首页游戏卡显示导入的数据包大小和可识别的版本号。启动器优先读取包内的 `AndroidManifest.xml`，读取失败时尝试从文件名识别版本。
启动器版本与构建来源见「设置 → 关于」。

数据目录随包名走：`/sdcard/Android/data/com.darkestdungeon.launcher/`、`/sdcard/Android/media/com.darkestdungeon.launcher/mods/`，
与原版游戏完全独立，第一次使用需要重新导入数据包和 mod。

## 自动打包

[Android APK](.github/workflows/android.yml) 在 GitHub Actions 运行原生测试、JVM 测试和 Release 编译。随后校验上游 `v1.8` APK 的 SHA-256，用 `tools/pack.py` 只合入指定的 9 个运行时文件，并检查宽屏、帧率、ASTC 和侧栏库。游戏数据包仍需自行导入。升级运行时时请同步核对下载地址、摘要与 `tools/pack.py` 中的指纹。

在仓库的 **Actions → Android APK** 打开一次成功的运行，从 **Artifacts** 下载 APK 和 `.apk.sha256`，保留 14 天。工作流不创建或发布 Release。

| 触发方式 | 产物与版本 |
| --- | --- |
| 推送 `main`、`ci/**`，向 `main` 提交 PR，或在分支上手动运行 | 生成独立的 `Darkest CI` 测试包。取当前提交可达的最高正式版本标签，无标签时取更新日志中的首个版本。追加运行编号和尝试次数，例如 `1.8-ci.87.2`。版本码取运行编号。 |
| 推送 `vX.Y` 或 `vX.Y.Z` 标签，或对该标签手动运行 | 正式包名，启动器版本取自标签，例如 `v1.10.3` 生成 `1.10.3`。版本码为 `主版本 × 1000000 + 次版本 × 1000 + 补丁号`，省略补丁号按 0 计算。 |

测试包使用 `com.darkestdungeon.launcher.ci`，与正式版的存档和 MOD 目录分开，不检查正式版更新。每次运行使用新生成的临时签名。**更换测试包前请先备份测试存档和 MOD**，签名不同需要卸载旧测试包。测试版快照单独存放在 `Documents/DarkestSaves-CI` 和 `Documents/DarkestMods-CI`。请只安装你信任的代码构建的 APK。

### 标签签名

标签构建始终输出已对齐的 `-unsigned.apk`，可下载后用原密钥离线签名。要启用自动签名，请在 **Settings → Environments** 创建 `android-release`，限制为发布标签，设置审批人，并只在该环境内添加以下 Secrets。签名任务使用独立的运行器，只下载本次构建产物，不检出仓库或执行项目脚本。

| Secret | 内容 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 正式 keystore 文件的 Base64 编码 |
| `ANDROID_STORE_PASSWORD` | 密钥库口令 |
| `ANDROID_KEY_ALIAS` | 签名密钥别名 |
| `ANDROID_KEY_PASSWORD` | 密钥口令 |

四项都留空时跳过签名，配置不完整或验证失败会使签名任务失败。签名成功后会额外生成可安装的 `DarkestLauncher-X.Y.apk` 和校验文件。上游正式仓库还会核对签名证书与 `v1.8` 一致。fork 的标签包沿用正式包名，签名不同无法覆盖安装，默认不检查上游更新。

## 构建

本地编译需要 JDK 17、Android SDK 36、Android NDK `27.2.12479018`，打完整包还需 Python 3.10+。

```bash
git clone https://github.com/charlotte114/DarkestLauncher.git
cd DarkestLauncher
./gradlew :app:assembleRelease
```

`app/build/outputs/apk/release/` 中的 APK 仅包含启动器。默认读取 `CHANGELOG.md` 中首个数字版本，也可用 `-PlauncherVersion=1.10.3` 指定。完整包可从已有的配套 APK 提取运行时，例如在上一步编译后执行以下命令。

```bash
python3 tools/pack.py --no-build --from /path/to/DarkestLauncher-1.8.apk --unsigned --require-enhancements
```

如需本地签名，在编译前配置根目录的 `keystore.properties`，打包时去掉 `--unsigned`。

```properties
storeFile=keystore/ddlauncher.jks
storePassword=******
keyAlias=ddlauncher
keyPassword=******
```

`keystore.properties`、`keystore/` 都在 `.gitignore` 里，不会被提交；没有这些文件就只会出未签名的包。

## 排查启动耗时

在下一次启动游戏前，保存同一台设备上的 `ddlauncher.log` 和 `crash/live-nx.log`。正式包的日志位于 `Android/data/com.darkestdungeon.launcher/files/`。在项目根目录运行以下命令，路径指向保存的日志。

```bash
python3 tools/startup_timing.py ddlauncher.log crash/live-nx.log
```

工具按启动次数列出从点击到各事件的毫秒数，缺失项显示为 `-`。仅提供启动器日志时也能查看发出启动请求和进入游戏 Activity 的耗时。原日志的 `[launch]` 行会列出发出请求前的 MOD 转换、贴图扫描和画面校验耗时。日志无法确定标题页何时可操作，测量这一步还需观察画面。

## 目录

```
app/              启动器 UI 与业务（Compose + Material 3）
workshop-core/    Steam CM 协议、工坊查询与下载
steam-protocol/   登录与 CM 连接
```

## 致谢

- [Apricityx/WorkshopAndroidDownloader](https://github.com/Apricityx/WorkshopAndroidDownloader) —— 工坊协议与下载引擎
- [ModinMobileSTS/Sts2MobileLauncher](https://github.com/ModinMobileSTS/Sts2MobileLauncher) —— 存档快照与日志查看的思路（MIT）

## 免责

本项目仅供学习与自用，不提供、不分发游戏本体。请使用自己合法持有的游戏副本；
因使用本工具造成的任何损失由使用者自负。

## License

MIT
