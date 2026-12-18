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

运行时来源的查找顺序：
    1. --from 指定的 apk
    2. 仓库上层目录里的游戏安装包（Darkest Dungeon_*.apk 之类）
    3. 上一次打好的 dist/DD-DarkestLauncher.apk（注意：这条是「从上一次成品里搬」，
       能用但会继承上一次的问题，来源干净时优先用 1/2）

依赖：Android SDK（build-tools 里有 zipalign / apksigner）、JDK、keystore.properties。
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


def wide_runtime(dex: bytes) -> bytes | None:
    """只处理核对过的 2.2.1。未知版本保留原样，设置页不会开放宽屏开关。"""
    # 版本号不够：即使 Java 代码没变，重新编译也可能让下面的字符串/方法索引失效。
    # 先认整份 DEX，再按偏移改。二次合包时来源也可能是已经处理过的启动器。
    patched_hash = "cd9a692119e9087974c83dfce0888c1d7c6331c0bc8366d89ce95a956ebc0ef1"
    digest = hashlib.sha256(dex).hexdigest()
    if digest == patched_hash:
        return dex
    if digest != "8115a9884efc548e5941e7f49ae52ade0a9e3eb6cc81b29441a0f74e616f5a8f":
        return None

    # NxActivity.resolution() 会拒绝非 16:9 的 persist.options.json，失败时仍返回
    # [1920,1080]。因此只改下拉框无效，而 layerSize() 用来计算备用尺寸的
    # [110,152) 恰好可以复用。关闭时回到 +152 调原方法，保留用户的画质档位。
    # 开启时跳到 +176，沿用原来的偶数对齐和 LAYER_W/H 赋值。1780×800 以 1.5 倍
    # 等比铺满 2670×1200，对应 1080 高的逻辑画布宽 2403，须与数据补丁同时切换。
    #
    # 上述位置相对 insns 起点，以字节计。DEX 的分支位移以 16 位指令单元计，
    # 所以 +132 到 +152 编码为 10，+144 到 +176 编码为 16。保留 21 个单元的长度。
    code_item = 242176
    words = (
        0x031a, 2394,              # const-string v3, "resolution"
        0x0412,                    # const/4 v4, 0
        0x306e, 1415, 0x0439,      # v9.getSharedPreferences(v3, v4)
        0x050c,                    # move-result-object v5
        0x3072, 107, 0x0435,       # v5.getString(v3, null)
        0x050c,                    # move-result-object v5
        0x0538, 10,                # if-eqz v5, +152
        0x0213, 1780, 0x0013, 800, # v2 = 1780, v0 = 800
        0x1028, 0, 0, 0,           # goto +176, nop × 3
    )
    result = bytearray(dex)
    # 新增的两个 invoke 都有 3 个参数（含接收者），原方法只预留了 2 个寄存器。
    struct.pack_into("<H", result, code_item + 4, 3)  # code_item.outs_size
    struct.pack_into("<21H", result, code_item + 16 + 110, *words)
    # Adler-32 的范围包含 SHA-1 字段，颠倒顺序会让 Android 拒绝加载 DEX。
    result[12:32] = hashlib.sha1(result[32:]).digest()
    struct.pack_into("<I", result, 8, zlib.adler32(result[12:]))
    if hashlib.sha256(result).hexdigest() != patched_hash:
        die("宽屏运行时与实测版本不一致，请检查 layerSize 指令及校验范围")
    return bytes(result)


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
            dst.writestr(info_, s.read(name))
            written.add(name)
        for info_, data in runtime:
            if info_.filename in written:
                if info_.filename == "classes4.dex":
                    die("启动器已占用 classes4.dex，不能安全合入游戏运行时")
                continue  # 产物里已有同名条目就保留产物自己的
            if info_.filename == "classes4.dex" and "assets/wide-2670.patch" in written:
                wide = wide_runtime(data)
                if wide is not None:
                    data = wide
                    dst.writestr("assets/wide-runtime", b"2670x1200-v1")
                    info("已接入 2.2.1 可选宽屏模式")
                else:
                    info("未识别的运行时，保留原版显示方式")
            dst.writestr(info_, data)
            written.add(info_.filename)
    return len(runtime)


def main():
    ap = argparse.ArgumentParser(description="打完整包（编译 + 合运行时 + 对齐 + 签名）")
    ap.add_argument("--no-build", action="store_true", help="跳过 gradle，直接用现有产物")
    ap.add_argument("--from", dest="source", help="运行时来源 apk（默认自动查找）")
    ap.add_argument("--offline", default="true", help="gradle 是否离线，默认 true")
    ap.add_argument("--out", help="输出路径，默认 dist/DD-DarkestLauncher.apk")
    args = ap.parse_args()

    t0 = time.time()
    root = repo_root()
    src_apk = root / "app/build/outputs/apk/release/app-release.apk"
    out = Path(args.out).resolve() if args.out else root / "dist" / APK_OUT_NAME
    stage = root / "build/tmp/pack-merge.apk"
    aligned = root / "build/tmp/pack-merge-aligned.apk"

    info(f"仓库 {root}")
    sdk = find_sdk(root)
    tools = find_build_tools(sdk)
    info(f"SDK {sdk}  build-tools {tools.name}")
    props = read_props(root)

    if not args.no_build:
        gradle_build(root, args.offline.strip().lower() not in ("false", "0", "no"))
    if not src_apk.is_file():
        die(f"没有 {src_apk}，先跑一次 gradlew :app:assembleRelease")

    source = pick_runtime_source(root, args.source)
    info(f"运行时来源 {source.name}（{source.stat().st_size / 1048576:.1f} MB）")

    info("合并运行时")
    n = merge(source, src_apk, stage)
    info(f"合入 {n} 个运行时条目")

    if aligned.exists():
        aligned.unlink()
    info("zipalign")
    run([tools / ("zipalign.exe" if is_windows() else "zipalign"), "-f", "-p", "4", stage, aligned])

    out.parent.mkdir(parents=True, exist_ok=True)
    if out.exists():
        out.unlink()
    ks = (root / props["storeFile"]).resolve()
    if not ks.is_file():
        die(f"签名文件不存在：{ks}")

    info("签名（v1/v2/v3/v4）")
    signer = tools / ("apksigner.bat" if is_windows() else "apksigner")
    run([
        signer, "sign",
        "--ks", ks,
        "--ks-pass", f"pass:{props['storePassword']}",
        "--ks-key-alias", props["keyAlias"],
        "--key-pass", f"pass:{props['keyPassword']}",
        "--v1-signing-enabled", "true",
        "--v2-signing-enabled", "true",
        "--v3-signing-enabled", "true",
        "--v4-signing-enabled", "true",
        "--out", out,
        aligned,
    ])

    info("校验签名")
    run([signer, "verify", "--print-certs", out])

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
    info(f"装机：adb install -r \"{out}\"")


if __name__ == "__main__":
    main()
