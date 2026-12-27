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
 * 宽屏补丁会校验原版引擎哈希，因此它写引擎前必须先 detach()，结束后再 apply()。
 */
final class FeaturePatch {
    private static final String ENGINE = "exefs/main";
    private static final int ENGINE_SIZE = 18_524_796;
    // NSO 头 0xA0 的 32 字节是未压缩代码段 [0x108, 0xE67038) 的 SHA-256。
    private static final int HASH_OFFSET = 0xA0;
    private static final int HASH_SIZE = 32;
    private static final int CODE_START = 0x108;
    private static final int CODE_END = 0xE67038;
    private enum Version { ORIGINAL, TOWN_ONLY, CURRENT, UNKNOWN }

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
    private static final String TMP_SUFFIX = ".ddfeature.tmp";

    private FeaturePatch() {
    }

    /** 返回是否实际改写了引擎文件；已经启用时直接返回 false。 */
    static boolean apply(File root) throws IOException {
        return set(root, true);
    }

    /** 还原为未启用功能层时的字节，供宽屏补丁校验原版或已知宽屏哈希。 */
    static boolean detach(File root) throws IOException {
        return set(root, false);
    }

    private static boolean set(File root, boolean enabled) throws IOException {
        File file = new File(root, ENGINE);
        if (!file.isFile() || file.length() != ENGINE_SIZE) {
            throw new IOException("未找到匹配的 2.2.1 引擎文件：" + ENGINE);
        }
        Version current = version(file);
        if (current == Version.UNKNOWN) {
            throw new IOException("版本不符或引擎文件已修改，已保留原文件：" + ENGINE);
        }
        Version expected = enabled ? Version.CURRENT : Version.ORIGINAL;
        if (current == expected) return false;

        byte[] data = Files.readAllBytes(file.toPath());
        if (data.length != ENGINE_SIZE) {
            throw new IOException("引擎文件大小不符，已保留原文件：" + ENGINE);
        }
        if (version(data) != current) {
            throw new IOException("引擎文件在检查期间发生变化，已保留原文件：" + ENGINE);
        }
        byte[] storedHash = Arrays.copyOfRange(data, HASH_OFFSET, HASH_OFFSET + HASH_SIZE);
        if (!MessageDigest.isEqual(storedHash, codeHash(data))) {
            throw new IOException("引擎校验失败，已保留原文件：" + ENGINE);
        }

        replace(data, enabled);
        System.arraycopy(codeHash(data), 0, data, HASH_OFFSET, HASH_SIZE);
        write(file, expected, data);
        return true;
    }

    // 宽屏记录的是装入功能补丁之前的指纹。只在内存副本中撤下完整新版，供逐文件核对。
    static boolean restoreCurrentImage(byte[] data) {
        if (data.length != ENGINE_SIZE || version(data) != Version.CURRENT ||
                !MessageDigest.isEqual(codeHash(data), Arrays.copyOfRange(data, HASH_OFFSET, HASH_OFFSET + HASH_SIZE))) {
            return false;
        }
        replace(data, false);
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
        if (version(data) == Version.UNKNOWN) return false;
        replace(data, false);
        System.arraycopy(codeHash(data), 0, data, HASH_OFFSET, HASH_SIZE);
        if (wide != null && (patch == null || !WidePatch.restoreBattleImage(data, patch, wide))) return false;
        return MessageDigest.isEqual(sha256().digest(data),
                hex("4f8e01a518ead95457aa153bf58977581e7066f1fa8df6eb80c2f427e71d0760"));
    }

    private static void replace(byte[] data, boolean enabled) {
        for (Edit edit : EDITS) {
            byte[] bytes = enabled ? edit.enabled : edit.original;
            System.arraycopy(bytes, 0, data, edit.offset, bytes.length);
        }
    }

    private static Version version(byte[][] words) {
        boolean original = true, current = true, townOnly = true;
        for (int i = 0; i < EDITS.length; i++) {
            boolean before = Arrays.equals(words[i], EDITS[i].original);
            boolean after = Arrays.equals(words[i], EDITS[i].enabled);
            original &= before;
            current &= after;
            townOnly &= i == 0 ? after : before;
        }
        if (original) return Version.ORIGINAL;
        if (current) return Version.CURRENT;
        return townOnly ? Version.TOWN_ONLY : Version.UNKNOWN;
    }

    private static Version version(byte[] data) {
        byte[][] words = new byte[EDITS.length][];
        for (int i = 0; i < EDITS.length; i++) {
            Edit edit = EDITS[i];
            words[i] = Arrays.copyOfRange(data, edit.offset, edit.offset + edit.original.length);
        }
        return version(words);
    }

    // 普通模式重复启动时只读几个小片段，不分配整份 18 MB 镜像。
    private static Version version(File file) throws IOException {
        byte[][] words = new byte[EDITS.length][];
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            for (int i = 0; i < EDITS.length; i++) {
                words[i] = new byte[EDITS[i].original.length];
                raf.seek(EDITS[i].offset);
                raf.readFully(words[i]);
            }
        }
        return version(words);
    }

    private static void write(File file, Version expected, byte[] data) throws IOException {
        Path target = file.toPath();
        Path tmp = target.resolveSibling("." + target.getFileName() + TMP_SUFFIX);
        try {
            Files.write(tmp, data);
            if (Files.size(tmp) != ENGINE_SIZE) {
                throw new IOException("引擎写入校验失败：" + ENGINE);
            }
            byte[] writtenHash = new byte[HASH_SIZE];
            try (RandomAccessFile raf = new RandomAccessFile(tmp.toFile(), "r")) {
                raf.seek(HASH_OFFSET);
                raf.readFully(writtenHash);
            }
            if (version(tmp.toFile()) != expected || !MessageDigest.isEqual(writtenHash, codeHash(tmp))) {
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

    private static byte[] codeHash(Path file) throws IOException {
        MessageDigest digest = sha256();
        byte[] buffer = new byte[64 * 1024];
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            raf.seek(CODE_START);
            long left = CODE_END - CODE_START;
            while (left > 0) {
                int size = (int) Math.min(buffer.length, left);
                raf.readFully(buffer, 0, size);
                digest.update(buffer, 0, size);
                left -= size;
            }
        }
        return digest.digest();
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
