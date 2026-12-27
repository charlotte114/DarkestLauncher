package moe.ddlauncher;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * 普通和宽屏共用的 2.2.1 修复。仅识别原版、仅含小镇修复的旧版和完整新版。
 * 同一次原子替换写入所有修改，混合或未知字节拒绝改动。
 * 开屏开关是独立选项：保留前端读取语言和战役的阶段，只跳过展示。
 * 宽屏补丁在内存中撤销功能层并核对整文件，成功后按当前选项 apply()。
 */
final class FeaturePatch {
    private static final String ENGINE = "exefs/main";
    static final int ENGINE_SIZE = 18_524_796;
    static final String STOCK_SHA256 = "4f8e01a518ead95457aa153bf58977581e7066f1fa8df6eb80c2f427e71d0760";
    // NSO 头 0xA0 的 32 字节是未压缩代码段 [0x108, 0xE67038) 的 SHA-256。
    private static final int HASH_OFFSET = 0xA0;
    private static final int HASH_SIZE = 32;
    private static final int CODE_START = 0x108;
    private static final int CODE_END = 0xE67038;
    private enum Version { ORIGINAL, TOWN_ONLY, CURRENT, UNKNOWN }
    private enum IntroState { ORIGINAL, SKIP, LEGACY, UNKNOWN }

    private static final class Edit {
        final int offset;
        final byte[] original, enabled;

        Edit(int offset, String original, String enabled) {
            this.offset = offset;
            this.original = hex(original);
            this.enabled = hex(enabled);
            if (this.original.length != this.enabled.length) throw new AssertionError("补丁长度不符");
        }
    }

    // 文件偏移 = VA + 0x108。各段指令的控制流及验证方法见 docs/widescreen.md。
    private static final Edit[] EDITS = {
        // 只有小镇右侧候选栏传入 w6=1。面板已打开时允许直接刷新角色。
        new Edit(0xCB1AF8, "e86e5890088d43f908514839880b0037", "350400351f2003d51f2003d51f2003d5"),
        // 战利品淡入的原始初值 0.0001f，放在前一函数返回后的对齐空位。
        new Edit(0xCF4B34, "00000000", "17b7d138"),
        // 合并等价的渐变完成判断，留出 0xCF4C28..40 检查战后演出队列和活动列表。
        new Edit(0xCF4BFC,
                "1f090071618601bd000100541f050071c101005401102e1e0020211e0101005468008052040000140820201e"
                        + "c1000054e8031f2a688201b904000014280080520200001448008052",
                "09050051618601bd3f050071e8010054090100122101231e0020211e610100542805090b688201b908000014"
                        + "490b57f9e91301b549e35df94ae75df93f010aeb6113015485030014"),
        // 只在战斗阶段 4、窗口尚未打开且已有掉落时等待。其余阶段直接走原版淡入。
        new Edit(0xCF5A48,
                "0820201e34008052740200b901010054e8e296d2281aa7f2088108aa68ca00f9e8e29652281aa772689a01b9",
                "49937bb93f110071c08eff540820201e34008052740200b9a10000548886ff18088108aa68ca00f9689a01b9")
    };
    // 以下是可选的开屏补丁，与上面的功能补丁表分开识别，可独立开关。
    // 初始化 VA 0x949024。模式 1 已在前一分支处理，0x949058 的 b.ls 让普通启动
    // 与模式 2 一样把当前和目标状态都设为 3，保留等待存储就绪、读取设置和枚举战役。
    private static final int INTRO_OFFSET = 0x94912C;
    private static final String END_LOG = "e02c00f000602991212d00b021e41891032d009063c40991026b805258aafd97";
    private static final String DISPATCH = "288a5890084943b91f050071800100541f090071";
    private static final byte[] INTRO = hex(END_LOG + DISPATCH + "c0000054");
    // 旧直达版从初始化直接跳到 5，漏读语言和战役。仅用于识别、迁移或关闭。
    private static final byte[] LEGACY_DIRECT = hex("288a5890084943b908010035a800805268aa1bb9e00313aa8516009417000014"
            + DISPATCH + "c0000054");
    private static final byte[] DIRECT = hex(END_LOG + DISPATCH + "c9000054");
    // ProgressForwardInternal 的状态 3 分支（VA 0x94F424），在 0x949D5C 读档返回后执行。
    // 不进入预告片，把当前和目标状态都置为 5，复用原版离开 PREAMBLE 的逻辑进入 START。
    // mov w8,#5; str w8,[x19,#0x1ba8]; str w8,[x19,#0x1bd0]; b 0x94f800
    private static final int LOADED_OFFSET = 0x94F52C;
    private static final byte[] LOADED = hex("8800805269e25bb9ea7f60b268d21bb9");
    private static final byte[] AFTER_LOAD = hex("a800805268aa1bb968d21bb9f4000014");
    private static final String TMP_SUFFIX = ".ddfeature.tmp";

    private FeaturePatch() {
    }

    /** 返回是否实际改写了引擎文件；已经启用时直接返回 false。 */
    static boolean apply(File root) throws IOException {
        return apply(root, false);
    }

    /** 功能补丁开启时，按本次选择安装或卸下开屏补丁。 */
    static boolean apply(File root, boolean skipIntro) throws IOException {
        return apply(root, skipIntro, false);
    }

    static boolean apply(File root, boolean skipIntro, boolean verifyExisting) throws IOException {
        return set(root, true, skipIntro, verifyExisting);
    }

    /** 还原为未启用功能层时的字节，供宽屏补丁校验原版或已知宽屏哈希。 */
    static boolean detach(File root) throws IOException {
        return set(root, false, false, false);
    }

    private static boolean set(File root, boolean enabled, boolean skipIntro, boolean verifyExisting) throws IOException {
        File file = new File(root, ENGINE);
        if (file.isFile() && file.length() < ENGINE_SIZE) {
            throw new EngineMismatch("引擎文件不完整，已保留原文件：" + ENGINE, GeometryKeyKt.sha256Hex(file));
        }
        if (!file.isFile() || file.length() != ENGINE_SIZE) {
            throw new IOException("未找到匹配的 2.2.1 引擎文件：" + ENGINE);
        }
        Version current;
        IntroState currentIntro;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            current = version(raf);
            currentIntro = introState(raf);
        }
        if (current == Version.UNKNOWN || currentIntro == IntroState.UNKNOWN) {
            throw new EngineMismatch("版本不符或引擎文件已修改，已保留原文件：" + ENGINE,
                    GeometryKeyKt.sha256Hex(file));
        }
        Version expected = enabled ? Version.CURRENT : Version.ORIGINAL;
        IntroState expectedIntro = enabled && skipIntro ? IntroState.SKIP : IntroState.ORIGINAL;
        boolean unchanged = current == expected && currentIntro == expectedIntro;
        if (unchanged) {
            // 升级后首次只读核验复用写入后的流式检查，无需分配整份 18 MB 镜像。
            if (verifyExisting && !verifyFile(file, expected, expectedIntro)) {
                throw new EngineMismatch("引擎校验失败，已保留原文件：" + ENGINE,
                        GeometryKeyKt.sha256Hex(file));
            }
            return false;
        }

        byte[] data = Files.readAllBytes(file.toPath());
        if (data.length != ENGINE_SIZE) {
            throw new IOException("引擎文件大小不符，已保留原文件：" + ENGINE);
        }
        if (version(data) != current || introState(data) != currentIntro) {
            throw new IOException("引擎文件在检查期间发生变化，已保留原文件：" + ENGINE);
        }
        byte[] storedHash = Arrays.copyOfRange(data, HASH_OFFSET, HASH_OFFSET + HASH_SIZE);
        if (!MessageDigest.isEqual(storedHash, codeHash(data))) {
            throw new EngineMismatch("引擎校验失败，已保留原文件：" + ENGINE,
                    GeometryKey.INSTANCE.digest(data));
        }

        replace(data, enabled, skipIntro);
        System.arraycopy(codeHash(data), 0, data, HASH_OFFSET, HASH_SIZE);
        write(file, expected, expectedIntro, data);
        return true;
    }

    // 宽屏记录的是装入功能补丁之前的指纹。只在内存副本中撤下完整新版，供逐文件核对。
    static boolean restoreCurrentImage(byte[] data) {
        return restoreForWide(data, true);
    }

    /** 宽屏升级也接受旧小镇版本，调用方仍须核对撤下功能层后的完整指纹。 */
    static boolean restoreForWide(byte[] data) {
        return restoreForWide(data, false);
    }

    private static boolean restoreForWide(byte[] data, boolean currentOnly) {
        if (data.length != ENGINE_SIZE) return false;
        Version current = version(data);
        if (currentOnly && current != Version.CURRENT) return false;
        IntroState intro = introState(data);
        if (current == Version.UNKNOWN || intro == IntroState.UNKNOWN ||
                (current == Version.ORIGINAL && intro == IntroState.ORIGINAL) ||
                !MessageDigest.isEqual(codeHash(data), Arrays.copyOfRange(data, HASH_OFFSET, HASH_OFFSET + HASH_SIZE))) {
            return false;
        }
        replace(data, false, false);
        System.arraycopy(codeHash(data), 0, data, HASH_OFFSET, HASH_SIZE);
        return true;
    }

    /** 只在内存副本中还原功能补丁和贴图容量，最后仍要求完整的原版指纹。 */
    static boolean supportsBattle(File root) throws IOException {
        return supportsBattle(root, null, null);
    }

    /** 在内存副本上核对并还原已知补丁，最后仍要求完整的原版指纹。 */
    static boolean supportsBattle(File root, WideGeometry wide, byte[] patch) throws IOException {
        File file = new File(root, ENGINE);
        if (file.length() != ENGINE_SIZE) return false;
        byte[] data = Files.readAllBytes(file.toPath());
        if (data.length != ENGINE_SIZE || !MessageDigest.isEqual(codeHash(data),
                Arrays.copyOfRange(data, HASH_OFFSET, HASH_OFFSET + HASH_SIZE))) return false;
        TextureReadLimit.patch(data, TextureReadLimit.STOCK);
        if (version(data) == Version.UNKNOWN || introState(data) == IntroState.UNKNOWN) return false;
        replace(data, false, false);
        // 宽屏逆向表会一并还原原始代码段摘要。不要在撤销宽屏指令前计算中间状态的摘要。
        if (wide == null) {
            System.arraycopy(codeHash(data), 0, data, HASH_OFFSET, HASH_SIZE);
        } else if (patch == null || !WidePatch.restoreBattleImage(data, patch, wide)) {
            return false;
        }
        return MessageDigest.isEqual(sha256().digest(data), hex(STOCK_SHA256));
    }

    /** 仅在校验失败后的内存副本上尝试恢复。任何未知改动都会使最终的整文件校验失败。 */
    static boolean recoverStockImage(byte[] image) {
        if (image.length != ENGINE_SIZE || version(image) == Version.UNKNOWN ||
                introState(image) == IntroState.UNKNOWN) return false;
        // 早期固定画面实验版本沿用了原版文件头。只识别这份完整的已知文件。
        if (GeometryKey.INSTANCE.digest(image).equals(
                "0ff78c4cc57eae09a7c3ef3de4e9a550d908e585a5fe39cf811b174793536c06")) {
            System.arraycopy(hex("e90e170b347d04539f02086b09010054096d1c53"), 0, image, 0x8D9E90, 20);
            System.arraycopy(hex("ff021e71"), 0, image, 0x8DA104, 4);
        }
        replace(image, false, false);
        System.arraycopy(codeHash(image), 0, image, HASH_OFFSET, HASH_SIZE);
        return MessageDigest.isEqual(sha256().digest(image), hex(STOCK_SHA256));
    }

    private static void replace(byte[] data, boolean enabled, boolean skipIntro) {
        for (Edit edit : EDITS) {
            byte[] bytes = enabled ? edit.enabled : edit.original;
            System.arraycopy(bytes, 0, data, edit.offset, bytes.length);
        }
        byte[] entry = skipIntro ? DIRECT : INTRO;
        byte[] loaded = skipIntro ? AFTER_LOAD : LOADED;
        System.arraycopy(entry, 0, data, INTRO_OFFSET, entry.length);
        System.arraycopy(loaded, 0, data, LOADED_OFFSET, loaded.length);
    }

    private static boolean matches(byte[] data, int start, byte[] expected) {
        for (int i = 0; i < expected.length; i++) {
            if (data[start + i] != expected[i]) return false;
        }
        return true;
    }

    private static IntroState introState(byte[] entry, int start, byte[] loaded, int after) {
        if (matches(entry, start, DIRECT)) {
            return matches(loaded, after, AFTER_LOAD) ? IntroState.SKIP : IntroState.UNKNOWN;
        }
        if (!matches(loaded, after, LOADED)) return IntroState.UNKNOWN;
        if (matches(entry, start, INTRO)) return IntroState.ORIGINAL;
        if (matches(entry, start, LEGACY_DIRECT)) return IntroState.LEGACY;
        return IntroState.UNKNOWN;
    }

    private static IntroState introState(byte[] data) {
        return introState(data, INTRO_OFFSET, data, LOADED_OFFSET);
    }

    // 普通模式重复启动时同样只读开屏补丁涉及的两段小片段。
    private static IntroState introState(RandomAccessFile raf) throws IOException {
        byte[] entry = new byte[INTRO.length];
        byte[] loaded = new byte[LOADED.length];
        raf.seek(INTRO_OFFSET);
        raf.readFully(entry);
        raf.seek(LOADED_OFFSET);
        raf.readFully(loaded);
        return introState(entry, 0, loaded, 0);
    }

    private static Version version(byte[] image, byte[][] words) {
        boolean original = true, current = true, townOnly = true;
        for (int i = 0; i < EDITS.length; i++) {
            byte[] data = image != null ? image : words[i];
            int start = image != null ? EDITS[i].offset : 0;
            boolean before = matches(data, start, EDITS[i].original);
            boolean after = matches(data, start, EDITS[i].enabled);
            original &= before;
            current &= after;
            townOnly &= i == 0 ? after : before;
        }
        if (original) return Version.ORIGINAL;
        if (current) return Version.CURRENT;
        return townOnly ? Version.TOWN_ONLY : Version.UNKNOWN;
    }

    private static Version version(byte[] data) {
        return version(data, null);
    }

    // 普通模式重复启动时只读几个小片段，不分配整份 18 MB 镜像。
    private static Version version(RandomAccessFile raf) throws IOException {
        byte[][] words = new byte[EDITS.length][];
        for (int i = 0; i < EDITS.length; i++) {
            words[i] = new byte[EDITS[i].original.length];
            raf.seek(EDITS[i].offset);
            raf.readFully(words[i]);
        }
        return version(null, words);
    }

    private static void write(File file, Version expected, IntroState expectedIntro, byte[] data) throws IOException {
        Path target = file.toPath();
        Path tmp = target.resolveSibling("." + target.getFileName() + TMP_SUFFIX);
        try {
            Files.write(tmp, data);
            if (!verifyFile(tmp.toFile(), expected, expectedIntro)) {
                throw new IOException("引擎写入校验失败：" + ENGINE);
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static byte[] codeHash(byte[] data) {
        MessageDigest digest = sha256();
        digest.update(data, CODE_START, CODE_END - CODE_START);
        return digest.digest();
    }

    private static boolean verifyFile(File file, Version expected, IntroState expectedIntro) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            if (raf.length() != ENGINE_SIZE || version(raf) != expected || introState(raf) != expectedIntro) return false;
            byte[] stored = new byte[HASH_SIZE];
            raf.seek(HASH_OFFSET);
            raf.readFully(stored);
            MessageDigest digest = sha256();
            byte[] buffer = new byte[64 * 1024];
            raf.seek(CODE_START);
            long left = CODE_END - CODE_START;
            while (left > 0) {
                int size = (int) Math.min(buffer.length, left);
                raf.readFully(buffer, 0, size);
                digest.update(buffer, 0, size);
                left -= size;
            }
            return MessageDigest.isEqual(stored, digest.digest());
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static byte[] hex(String value) {
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) Integer.parseInt(value.substring(2 * i, 2 * i + 2), 16);
        }
        return result;
    }
}
