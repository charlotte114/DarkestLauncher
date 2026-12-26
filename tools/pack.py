#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
打完整包：gradle 出 launcher 的 release apk → 合入游戏移植运行时 → zipalign → 用 keystore 签名。

为什么需要这一步：
    launcher 自己只编译启动器代码（几 MB），游戏运行时（classes4.dex、libddport.so、
    assets/ui_merge_base.zip 等）不在源码里，得从游戏安装包里搬。所以仓库里没有
    gradlew assembleRelease 直接产出的成品，必须再合一次。

用法（在仓库任意位置执行都行）：
    python tools/pack.py                # 编译 + 合并 + 签名，输出 dist/DD-DarkestLauncher.apk
    python tools/pack.py --no-build     # 跳过 gradle，直接用现有 build 产物
    python tools/pack.py --from D:/path/to/game.apk   # 指定运行时来源（默认自动找）
    python tools/pack.py --offline false              # 允许 gradle 联网拉依赖
    python tools/pack.py --unsigned                   # 只合并和对齐，留给外部签名

运行时来源的查找顺序：
    1. --from 指定的 apk
    2. 仓库上层目录里的游戏安装包（Darkest Dungeon_*.apk 之类）
    3. 上一次打好的 dist/DD-DarkestLauncher.apk（注意：这条是「从上一次成品里搬」，
       能用但会继承上一次的问题，来源干净时优先用 1/2）

依赖：Android SDK（build-tools 里有 zipalign / apksigner）、JDK、签名时需 keystore.properties。
需要 .gitignore 里那几项：keystore.properties、keystore/ 都不能进仓库。
"""
import argparse
import hashlib
import os
import re
import shutil
import struct
import subprocess
import sys
import time
import zipfile
import zlib
from pathlib import Path

# 这些条目来自游戏安装包，launcher 源码里没有
# 注意：不带 assets/nx/exefs/main（18MB）——游戏会改读手机数据包里的
# files/nx/exefs/main（NxActivity.data() 分支），包小 18MB，功能一样。
# 数据包没导的全新手机反正要先导数据包才能玩，所以永远不需要带它。
RUNTIME = [
    "classes4.dex",
    "lib/arm64-v8a/libc++_shared.so",
    "lib/arm64-v8a/libddastc.so",
    "lib/arm64-v8a/libddnx.so",
    "lib/arm64-v8a/libddport.so",
    "assets/base_png.txt",
    "assets/layout_keys.txt",
    "assets/pc_fonts.zip",
    "assets/ui_merge_base.zip",
]

SIG_SUFFIX = (".sf", ".rsa", ".dsa", ".ec")
APK_OUT_NAME = "DD-DarkestLauncher.apk"


def repo_root() -> Path:
    """脚本放在 <repo>/tools/pack.py"""
    return Path(__file__).resolve().parent.parent


def is_windows() -> bool:
    return os.name == "nt"


def die(msg: str) -> None:
    print(f"[x] {msg}", file=sys.stderr)
    sys.exit(1)


def info(msg: str) -> None:
    print(f"[*] {msg}")


# ---------------------------------------------------------------- SDK / 签名

def find_sdk(root: Path) -> Path:
    """环境变量 → local.properties → 常见安装位置"""
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        v = os.environ.get(key)
        if v and Path(v).is_dir():
            return Path(v)

    local = root / "local.properties"
    if local.is_file():
        for line in local.read_text(encoding="utf-8", errors="ignore").splitlines():
            m = re.match(r"\s*sdk\.dir\s*=\s*(.+)$", line)
            if m:
                p = Path(m.group(1).strip().replace("\\\\", "\\").replace("\\:", ":"))
                if p.is_dir():
                    return p

    for guess in ("D:/Android/SDK", "C:/Android/SDK", str(Path.home() / "Android/Sdk")):
        if Path(guess).is_dir():
            return Path(guess)
    die("找不到 Android SDK，设 ANDROID_HOME 或在 local.properties 里写 sdk.dir")


def find_build_tools(sdk: Path) -> Path:
    """取版本号最大、且 zipalign 和 apksigner 都在的那个 build-tools"""
    bt = sdk / "build-tools"
    if not bt.is_dir():
        die(f"{bt} 不存在，装一下 Android SDK Build-Tools")
    signer = "apksigner.bat" if is_windows() else "apksigner"
    align = "zipalign.exe" if is_windows() else "zipalign"

    def version_key(p: Path):
        parts = re.findall(r"\d+", p.name)
        return [int(x) for x in parts] or [0]

    usable = [d for d in bt.iterdir() if (d / signer).is_file() and (d / align).is_file()]
    if not usable:
        die(f"{bt} 下没有同时包含 zipalign 和 apksigner 的版本")
    return sorted(usable, key=version_key)[-1]


def read_props(root: Path) -> dict:
    f = root / "keystore.properties"
    if not f.is_file():
        die("缺少 keystore.properties（storeFile / storePassword / keyAlias / keyPassword）")
    out = {}
    for line in f.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        out[k.strip()] = v.strip()
    for k in ("storeFile", "storePassword", "keyAlias", "keyPassword"):
        if not out.get(k):
            die(f"keystore.properties 缺 {k}")
    return out


# ---------------------------------------------------------------- 运行时来源

def zip_has_runtime(apk: Path) -> bool:
    try:
        with zipfile.ZipFile(apk) as z:
            names = set(z.namelist())
    except Exception:
        return False
    # 游戏原包里 dex 叫 classes.dex，合进 launcher 时改名成 classes4.dex
    if "classes4.dex" not in names and "classes.dex" in names:
        names.add("classes4.dex")
    return all(n in names for n in RUNTIME)


def pick_runtime_source(root: Path, explicit: str | None) -> Path:
    if explicit:
        p = Path(explicit).expanduser().resolve()
        if not p.is_file():
            die(f"--from 指定的文件不存在：{p}")
        if not zip_has_runtime(p):
            die(f"{p} 里缺少运行时条目，不像是完整的游戏包")
        return p

    # 上层目录里的游戏安装包
    parent = root.parent
    candidates = []
    for f in parent.glob("*.apk"):
        if f.name.lower().startswith("dd-darkestlauncher"):
            continue
        if zip_has_runtime(f):
            candidates.append(f)
    if candidates:
        candidates.sort(key=lambda p: p.stat().st_size, reverse=True)
        return candidates[0]

    # 兜底：上一次的成品
    prev = root / "dist" / APK_OUT_NAME
    if prev.is_file() and zip_has_runtime(prev):
        info("警告：运行时从上一次的成品里搬的，来源是 dist/ 里的旧包")
        return prev

    die("找不到带运行时的安装包：把游戏 APK 放到仓库上层目录，或用 --from 指定")


# ---------------------------------------------------------------- 各步骤

def run(cmd, **kw):
    print("    $", " ".join(str(c) for c in cmd))
    return subprocess.run([str(c) for c in cmd], check=True, **kw)


def gradle_build(root: Path, offline: bool):
    wrapper = root / ("gradlew.bat" if is_windows() else "gradlew")
    if not wrapper.is_file():
        die(f"找不到 {wrapper}（Linux/macOS 上先 chmod +x gradlew）")
    cmd = [wrapper, ":app:assembleRelease"]
    if offline:
        cmd.append("--offline")
    info("编译 release apk" + ("（offline）" if offline else ""))
    run(cmd, cwd=root)


WIDE_DEX = "11bb264ea11c9320d7938217163c09636b883f707e0f31ef76d2a80137167d23"
FPS_DEX = "3478093d8c1182d1ff444324214da99470e91826141a6a682a1c01316b554723"
NX_LIB = "lib/arm64-v8a/libddnx.so"
STOCK_NX = "fcae5e43f52600aa04eac0dc637f5b890da8c26d3f9d1fb5da7312295d013983"
FPS_NX = "eada420b6de9b0ec0054aa353641affdcd113abd403da13b19bc128059226d44"
ASTC_LIB = "lib/arm64-v8a/libddastc.so"
ASTC_SHA256 = "a16f773818daa5839269b4fb4f1c3382f1139a21a66ce196d24d23cb3eb4cfb4"


def wide_runtime(dex: bytes) -> bytes | None:
    """按指纹识别 2.2.1 原版、#4 固定版和本版。未知来源原样保留。"""
    # DEX 中的偏移、方法号和字符串索引都会随编译变化。不能仅凭 APK 版本号判断。
    digest = hashlib.sha256(dex).hexdigest()
    if digest in (WIDE_DEX, FPS_DEX):
        return dex
    if digest not in {
        "8115a9884efc548e5941e7f49ae52ade0a9e3eb6cc81b29441a0f74e616f5a8f",
        "cd9a692119e9087974c83dfce0888c1d7c6331c0bc8366d89ce95a956ebc0ef1",
    }:
        return None

    # 两个方法均原地替换，不移动后续代码。注释中的 +N 是距 insns 起始位置的
    # 字节数，而分支指令的相对位移以 16 位单元计。空余位置用 nop 填充。
    result = bytearray(dex)

    def replace(code_item, start, end, words):
        payload = struct.pack(f"<{len(words)}H", *words)
        if len(payload) > end - start:
            die("绘制层指令超过原方法的可用空间")
        base = code_item + 16
        result[base + start:base + end] = payload.ljust(end - start, bytes(1))

    # NxActivity.layerSize() 的前半段原来只计算备用 16:9 尺寸。普通模式继续走
    # +152 的 resolution()，它始终返回用户档位或 1920×1080。宽屏模式只读启动器
    # 提交的内部 "宽x高" 值，不能读 persist.options.json，那里会过滤非 16:9。
    # 复用已有的 split、parseInt 引用。#4 的 "1780x800" 也可直接读取。
    struct.pack_into("<H", result, 242176 + 4, 3)  # outs_size 含接收者，原来只有 2
    replace(242176, 0, 152, (
        0x0213, 1920, 0x0013, 1080,  # v2/v0，保留旧方法的空值兜底
        0x031a, 2394, 0x0412,        # v3 = "resolution", v4 = 0
        0x306e, 1415, 0x0439, 0x050c,  # v5 = v9.getSharedPreferences(v3, 0)
        0x3072, 107, 0x0435, 0x050c,   # v5 = v5.getString(v3, null)
        0x0538, 61,                  # +30: if-eqz v5 -> +152
        0x031a, 2730,                # v3 = "x"
        0x206e, 618, 0x0035, 0x050c, # v5 = v5.split(v3)
        0x0312, 0x0446, 0x0305,      # v4 = v5[0]
        0x1071, 564, 4, 0x020a,      # v2 = Integer.parseInt(v4)
        0x1312, 0x0446, 0x0305,      # v4 = v5[1]
        0x1071, 564, 4, 0x000a,      # v0 = Integer.parseInt(v4)
        0x3328,                      # +74 -> +176，沿用偶数对齐和 LAYER_W/H 赋值
    ))

    # LayerView.onMeasure()。原版宽高取偶之后，9W−16H 只能是 0 或 16
    # （例如 1360×765 会被截成 1360×764）。WideGeometry 保证宽屏的差值 > 16。
    # 宽屏直接使用 MeasureSpec 给出的整个 View，避免偶数绘制层与屏幕比例
    # 不能精确约分时又留下黑边。普通档位仍按原公式内接，点击换算仍由 touch() 做。
    replace(239192, 16, 94, (
        0x0071, 1397, 0, 0x020a,    # v2 = LAYER_H
        0x0071, 1398, 0, 0x040a,    # v4 = LAYER_W
        0x00da, 0x0904,             # v0 = 9 * v4
        0x01da, 0x1002, 0x01d8, 0x1001,  # v1 = 16 * v2 + 16
        0x1036, 25,                 # +44: if-gt v0, v1 -> +94 setMeasuredDimension
        0x0092, 0x0207,             # v0 = viewW * LAYER_H
        0x0192, 0x0408,             # v1 = viewH * LAYER_W
        0x1037, 5,                  # +56: if-le v0, v1 -> +66
        0x0793, 0x0201, 0x0f28,     # v7 = v1 / LAYER_H, +64 -> +94
        0x0893, 0x0400,             # v8 = v0 / LAYER_W
    ))
    # Adler-32 覆盖 SHA-1 字段，顺序不能反。
    result[12:32] = hashlib.sha1(result[32:]).digest()
    struct.pack_into("<I", result, 8, zlib.adler32(result[12:]))
    if hashlib.sha256(result).hexdigest() != WIDE_DEX:
        die("动态宽屏运行时校验失败，请重新核对两处指令和偏移")
    return bytes(result)


def frame_runtime(dex: bytes, lib: bytes) -> tuple[bytes, bytes] | None:
    """2.2.1 有两道限帧。Surface 请求和 EGL 排帧须配套，未知版本不拼装。"""
    dex_id = hashlib.sha256(dex).hexdigest()
    lib_id = hashlib.sha256(lib).hexdigest()
    if dex_id not in (WIDE_DEX, FPS_DEX) or lib_id not in (STOCK_NX, FPS_NX):
        if dex_id == FPS_DEX or lib_id == FPS_NX:
            die("帧率运行时与覆盖文件不配套，请从原版 2.2.1 重新打包")
        return None

    # NxActivity.surfaceChanged 在每次 nxSurface 之前调用 panelAt60()。沿用它按
    # 物理像素宽高匹配 Display.Mode 的循环和 try/catch，绝不能为提帧切换分辨率。
    # 复用两段硬编码「60 Hz」的日志空间，保持后续地址、异常表和宽屏补丁不动。
    # 以下偏移从方法的 insns 起算，单位是字节，分支的相对距离单位是 16 位字。
    panel = bytearray(dex)
    method = 242776
    struct.pack_into("<H", panel, method, 12)  # this 移至 v11，v9=屏幕 Hz，v10=目标 FPS

    def code(offset, *words):
        struct.pack_into(f"<{len(words)}H", panel, method + 16 + offset, *words)

    code(4, 0xb807, 0x4428, 0, 0)  # v8=this，先到 +142 读取用户选择
    code(98, 0x9701, 0)  # 将 abs(mode.refreshRate - 60f) 的常数换成 v9
    code(124, 0x2828)  # 找到匹配模式后直接到 +204 设置窗口属性
    # 未匹配时仅重试一次原版 60 Hz。原版也未匹配则交给系统，传 0 撤销自定义排帧。
    code(132, 0x0a38, 65, 0x0a12, 0x0029, 25)
    code(142,
         0x0a12, 0x011a, 1586,                    # v10=0，v1="fixRefreshRate"
         0x306e, 1415, 0x0a18, 0x020c,             # v2=getSharedPreferences(v1,0)
         0x3072, 107, 0x0a12, 0x010c,              # v1=v2.getString(v1,null)
         0x0138, 12, 0x0029, 53, 0, 0,             # 未设置到 +188，其余到 +274 校验
         0x0913, 60, 0x9a34, 4, 0xa982, 0x0328,    # 30 FPS 也使用 60 Hz 面板
         0x0915, 0x4270, 0x106e, 1418, 8, 0x010c,  # v1=getWindowManager()
         0x0029, 0xffa2)                            # 回到原始 +12
    code(232, 0x6432, 15)  # 面板已是期望模式，也要给 EGL 提交一次
    # nxPerf(fd, description) 的负 fd 原本直接返回。只为本版保留 -1024+目标值，
    # 让现有 JNI 传递一个整数。普通文件描述符和原版的失败值 -1 仍走原流程。
    code(262, 0xaad0, 0xfc00, 0x2071, 1443, 0x000a, 0x000e)
    code(274, 0x1071, 564, 1, 0x0a0a,              # v10=Integer.parseInt(v1)
         0x0913, 30, 0x9a32, 0xffc9,               # 30 或 60..240 才会提交
         0x0913, 60, 0x9a34, 0xffb1,
         0x0913, 240, 0x9a36, 0xffad,
         0x0029, 0xffbf, *([0] * 20))
    panel[12:32] = hashlib.sha1(panel[32:]).digest()
    struct.pack_into("<I", panel, 8, zlib.adler32(panel[12:]))

    # 原库在建 Surface、重建和切帧率时三次解析 ANativeWindow_setFrameRate，
    # 却从未调用它。复用这三段空间及独占指针槽 0x1e06d0，不动 EGL 上下文管理。
    # 只改 eglPresentationTimeANDROID 的时间间隔，游戏逻辑计时与动画保持原样。
    nx = bytearray(lib)

    def arm(start, end, *words):
        payload = struct.pack(f"<{len(words)}I", *words)
        if len(payload) > end - start:
            die("排帧指令超出预留范围")
        nx[start:end] = payload.ljust(end - start, bytes(1))

    arm(0xb53c4, 0xb53c8, 0x37FDD6A2)  # nxPerf: tbnz w2,#31,0xb0e98
    arm(0xb0e94, 0xb0ec0,
        0x1400000B,                              # 重建 Surface 时直接到原 +0xb0ec0
        0x11100048, 0x7103C11F, 0x54023BC8,      # w8=fd+1024，无符号 >240 直接返回
        0x34000068, 0x7100791F, 0x54023B63,      # 仅写入 0 或 >=30
        0x90000989, 0xB906D128, 0x140011D8)      # str w8,[0x1e06d0]，回原 epilogue
    arm(0xb0f78, 0xb0f7c, 0x17FFFEBA)  # nx_eglSwapBuffers 到 0xb0a60
    arm(0xb0a5c, 0xb0a8c,
        0x1400000C,                              # 创建 Surface 时跳过借用区
        0xB946D349, 0x34000069,                   # w9=[x26+0x6d0]，0 保留原分支
        0x1E230120, 0x1400014E,                   # s0=float(w9)，回 0xb0fa4
        0xB4002968, 0x14000142)                   # 原 cbz x8，继续读取游戏 60/30 档
    # 原缓存初值 60 会漏掉首帧日志。这里为 0 使首帧和目标变化时各记录一次，
    # 数据段的文件偏移比虚拟地址 0x12b990 少 0x8000。目标值不是实测 FPS。
    nx[0x123990:0x123994] = bytes(4)
    nx[0x77af5:0x77af5 + 27] = b"nx: fps target=%d".ljust(27, bytes(1))
    arm(0xb0fb8, 0xb0fec,
        0xBD099380, 0x1E380003, 0x52800080,      # 缓存 s0，w3=目标，w0=INFO
        0x70E3F8A1, 0x30E35962, 0x94015F09,      # __android_log_print，tag=dd
        0x14000007)                              # 原逻辑清除旧时间戳
    if hashlib.sha256(panel).hexdigest() != FPS_DEX or hashlib.sha256(nx).hexdigest() != FPS_NX:
        die("帧率运行时校验失败，请核对 DEX 和 libddnx.so")
    return bytes(panel), bytes(nx)


def merge(start: Path, src: Path, stage: Path):
    """合入运行时，并只在配套运行时存在时标记宽屏可用。"""
    stage.parent.mkdir(parents=True, exist_ok=True)
    if stage.exists():
        stage.unlink()

    with zipfile.ZipFile(start) as z:
        runtime = []
        for n in RUNTIME:
            override = repo_root() / "runtime_patch" / n
            if override.is_file():
                info(f"运行时覆盖 {n} <- runtime_patch/")
                if n in z.namelist():
                    zi = z.getinfo(n)
                else:
                    zi = zipfile.ZipInfo(n, time.localtime()[:6])
                    zi.compress_type = zipfile.ZIP_DEFLATED
                    zi.external_attr = 0o644 << 16
                runtime.append((zi, override.read_bytes()))
            elif n in z.namelist():
                runtime.append((z.getinfo(n), z.read(n)))
            elif n == "classes4.dex" and "classes.dex" in z.namelist():
                # 游戏原包：classes.dex 就是运行时那份 dex
                info("运行时 classes4.dex <- 原包 classes.dex")
                src_info = z.getinfo("classes.dex")
                dst_info = zipfile.ZipInfo("classes4.dex", src_info.date_time)
                dst_info.compress_type = src_info.compress_type
                dst_info.external_attr = src_info.external_attr
                runtime.append((dst_info, z.read("classes.dex")))
            else:
                die(f"运行时来源里缺少 {n}")

    written = set()
    with zipfile.ZipFile(src) as s, zipfile.ZipFile(stage, "w") as dst:
        for info_ in s.infolist():
            name = info_.filename
            low = name.lower()
            # 旧签名一旦改了内容就失效，必须全部丢掉重签
            if name.startswith("META-INF/") and low.endswith(SIG_SUFFIX + (".mf",)):
                continue
            if name in ("assets/fps-runtime", "assets/wide-runtime", "assets/astc-runtime"):
                continue  # 能力标记只能由本次实际合入的运行时产生
            dst.writestr(info_, s.read(name))
            written.add(name)
        libs = {entry.filename: data for entry, data in runtime}
        for info_, data in runtime:
            if info_.filename in written:
                if info_.filename == "classes4.dex":
                    die("启动器已占用 classes4.dex，不能安全合入游戏运行时")
                continue  # 产物里已有同名条目就保留产物自己的
            if info_.filename == "classes4.dex" and "assets/widescreen.patch" in written:
                wide = wide_runtime(data)
                if wide is not None:
                    data = wide
                    dst.writestr("assets/wide-runtime", b"aspect-v2")
                    info("已接入 2.2.1 可选宽屏模式")
                    # RUNTIME 中 classes4.dex 在 libddnx.so 前面。不得向已含同名
                    # 库的启动器只写 DEX 半边，否则界面会错误地声称能解锁。
                    pair = frame_runtime(data, libs[NX_LIB]) if NX_LIB not in written else None
                    if pair is not None:
                        data, libs[NX_LIB] = pair
                        dst.writestr("assets/fps-runtime", b"panel-egl-v1")
                        info("已接入 2.2.1 可选屏幕刷新率和 EGL 排帧")
                        # 这组 DEX、nxMods 登记时序和编码器才验证过 ASTC 镜像。未知组合仍可正常打包。
                        if ASTC_LIB not in written and hashlib.sha256(libs[ASTC_LIB]).hexdigest() == ASTC_SHA256:
                            dst.writestr("assets/astc-runtime", b"nxmods-v1")
                            info("已接入可选 MOD 贴图 ASTC 缓存")
                    else:
                        info("没有配套的原生库，保留原版帧率")
                else:
                    info("未识别的运行时，保留原版显示方式")
            elif info_.filename == NX_LIB:
                data = libs[NX_LIB]
            dst.writestr(info_, data)
            written.add(info_.filename)
    return len(runtime)


def sign(tools: Path, root: Path, props: dict, aligned: Path, out: Path):
    ks = (root / props["storeFile"]).resolve()
    if not ks.is_file():
        die(f"签名文件不存在：{ks}")

    info("签名（v1/v2/v3/v4）")
    signer = tools / ("apksigner.bat" if is_windows() else "apksigner")
    # run 会打印命令，口令只交给 apksigner 的子进程环境。
    run([
        signer, "sign",
        "--ks", ks,
        "--ks-pass", "env:DD_STORE_PASSWORD",
        "--ks-key-alias", props["keyAlias"],
        "--key-pass", "env:DD_KEY_PASSWORD",
        "--v1-signing-enabled", "true",
        "--v2-signing-enabled", "true",
        "--v3-signing-enabled", "true",
        "--v4-signing-enabled", "true",
        "--out", out,
        aligned,
    ], env={**os.environ, "DD_STORE_PASSWORD": props["storePassword"], "DD_KEY_PASSWORD": props["keyPassword"]})
    run([signer, "verify", "--print-certs", out])


def main():
    ap = argparse.ArgumentParser(description="打完整包（编译 + 合运行时 + 对齐 + 签名）")
    ap.add_argument("--no-build", action="store_true", help="跳过 gradle，直接用现有产物")
    ap.add_argument("--from", dest="source", help="运行时来源 apk（默认自动查找）")
    ap.add_argument("--offline", default="true", help="gradle 是否离线，默认 true")
    ap.add_argument("--out", help="输出路径，默认 dist/DD-DarkestLauncher.apk")
    ap.add_argument("--unsigned", action="store_true", help="输出已对齐的未签名 APK，供外部签名")
    ap.add_argument("--require-enhancements", action="store_true", help="缺少宽屏、帧率、ASTC 或战斗库时停止打包")
    args = ap.parse_args()

    t0 = time.time()
    root = repo_root()
    release = root / "app/build/outputs/apk/release"
    src_apk = release / ("app-release.apk" if (root / "keystore.properties").is_file() else "app-release-unsigned.apk")
    default_name = "DD-DarkestLauncher-unsigned.apk" if args.unsigned else APK_OUT_NAME
    out = Path(args.out).resolve() if args.out else root / "dist" / default_name
    stage = root / "build/tmp/pack-merge.apk"
    aligned = root / "build/tmp/pack-merge-aligned.apk"

    info(f"仓库 {root}")
    sdk = find_sdk(root)
    tools = find_build_tools(sdk)
    info(f"SDK {sdk}  build-tools {tools.name}")
    props = None if args.unsigned else read_props(root)

    if not args.no_build:
        gradle_build(root, args.offline.strip().lower() not in ("false", "0", "no"))
    if not src_apk.is_file():
        die(f"没有 {src_apk}，先跑一次 gradlew :app:assembleRelease")

    source = pick_runtime_source(root, args.source)
    info(f"运行时来源 {source.name}（{source.stat().st_size / 1048576:.1f} MB）")

    info("合并运行时")
    n = merge(source, src_apk, stage)
    info(f"合入 {n} 个运行时条目")
    if args.require_enhancements:
        with zipfile.ZipFile(stage) as z:
            for name in (*RUNTIME, "assets/wide-runtime", "assets/fps-runtime", "assets/astc-runtime",
                         "lib/arm64-v8a/libdd_battle.so"):
                if name not in z.namelist() or z.getinfo(name).file_size == 0:
                    die(f"缺少必需的运行时组件：{name}")

    if aligned.exists():
        aligned.unlink()
    info("zipalign")
    align = tools / ("zipalign.exe" if is_windows() else "zipalign")
    run([align, "-f", "-p", "4", stage, aligned])

    out.parent.mkdir(parents=True, exist_ok=True)
    if props is None:
        shutil.copyfile(aligned, out)
    else:
        sign(tools, root, props, aligned, out)
    run([align, "-c", "-p", "4", out])

    # 清掉中间产物，别让 build/tmp 越堆越多
    for tmp in (stage, aligned):
        try:
            tmp.unlink()
        except OSError:
            pass

    size = out.stat().st_size
    print()
    info(f"完成 {out}")
    info(f"大小 {size / 1048576:.2f} MB（{size} 字节）")
    info(f"耗时 {time.time() - t0:.1f}s")
    if args.unsigned:
        info("已对齐，需签名后才能安装")
    else:
        info(f"装机：adb install -r \"{out}\"")


if __name__ == "__main__":
    main()
