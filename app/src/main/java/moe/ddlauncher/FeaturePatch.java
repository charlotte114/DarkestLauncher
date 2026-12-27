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
 * 小镇角色面板打开后，右侧候选栏再次点击会被输入忙标志和角色状态检查拦住。
 * 只让候选栏点击（调用 0xCB19B0 时 w6=1）在面板已打开时直接进入刷新流程。
 * 修改固定落在 2.2.1 引擎的四个指令上，命中未知字节就拒绝改动。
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
    // 0xCB19F0 的文件偏移 = VA + 0x108。原始四条指令依次校验输入忙标志。
    private static final int PATCH_OFFSET = 0xCB1AF8;
    private static final byte[] ORIGINAL = hex("e86e5890088d43f908514839880b0037");
    // cbnz w21, #0xCB1A74; nop; nop; nop
    // w21 在函数入口由 w6 赋值，只有右侧候选栏点击传入 1。
    private static final byte[] ENABLED = hex("350400351f2003d51f2003d51f2003d5");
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
        byte[] currentWords = readWords(file);
        boolean original = Arrays.equals(currentWords, ORIGINAL);
        boolean active = Arrays.equals(currentWords, ENABLED);
        if (!original && !active) {
            throw new IOException("版本不符或引擎文件已修改，已保留原文件：" + ENGINE);
        }
        if (enabled == active) return false;

        byte[] data = Files.readAllBytes(file.toPath());
        if (data.length != ENGINE_SIZE) {
            throw new IOException("引擎文件大小不符，已保留原文件：" + ENGINE);
        }
        byte[] actualWords = Arrays.copyOfRange(data, PATCH_OFFSET, PATCH_OFFSET + ORIGINAL.length);
        if (!Arrays.equals(actualWords, active ? ENABLED : ORIGINAL)) {
            throw new IOException("引擎文件在检查期间发生变化，已保留原文件：" + ENGINE);
        }
        byte[] storedHash = Arrays.copyOfRange(data, HASH_OFFSET, HASH_OFFSET + HASH_SIZE);
        if (!MessageDigest.isEqual(storedHash, codeHash(data))) {
            throw new IOException("引擎校验失败，已保留原文件：" + ENGINE);
        }

        byte[] expectedWords = enabled ? ENABLED : ORIGINAL;
        System.arraycopy(expectedWords, 0, data, PATCH_OFFSET, expectedWords.length);
        System.arraycopy(codeHash(data), 0, data, HASH_OFFSET, HASH_SIZE);
        write(file, expectedWords, data);
        return true;
    }

    /** Read-only final check after this process has validated the same main image. */
    static boolean verifyCurrent(File root) throws IOException {
        File file = new File(root, ENGINE);
        if (!file.isFile() || file.length() != ENGINE_SIZE) {
            throw new IOException("未找到匹配的 2.2.1 引擎文件：" + ENGINE);
        }
        if (!Arrays.equals(readWords(file), ENABLED)) return false;
        byte[] data = Files.readAllBytes(file.toPath());
        if (!isMarked(data)) return false;
        byte[] stored = Arrays.copyOfRange(data, HASH_OFFSET, HASH_OFFSET + HASH_SIZE);
        if (!MessageDigest.isEqual(stored, codeHash(data))) {
            throw new IOException("引擎校验失败，保留原文件：" + ENGINE);
        }
        return true;
    }

    static boolean isMarked(byte[] data) {
        return data.length == ENGINE_SIZE && Arrays.equals(
                Arrays.copyOfRange(data, PATCH_OFFSET, PATCH_OFFSET + ENABLED.length), ENABLED);
    }

    /** 侧栏只识别实测引擎。在内存副本上撤销已知的两个可选补丁，不触碰磁盘。 */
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
        if (isMarked(data)) System.arraycopy(ORIGINAL, 0, data, PATCH_OFFSET, ORIGINAL.length);
        System.arraycopy(codeHash(data), 0, data, HASH_OFFSET, HASH_SIZE);
        if (wide != null && (patch == null || !WidePatch.restoreBattleImage(data, patch, wide))) return false;
        return MessageDigest.isEqual(sha256().digest(data),
                hex("4f8e01a518ead95457aa153bf58977581e7066f1fa8df6eb80c2f427e71d0760"));
    }

    private static byte[] readWords(File file) throws IOException {
        byte[] result = new byte[ORIGINAL.length];
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(PATCH_OFFSET);
            raf.readFully(result);
        }
        return result;
    }

    private static void write(File file, byte[] expectedWords, byte[] data) throws IOException {
        Path target = file.toPath();
        Path tmp = target.resolveSibling("." + target.getFileName() + TMP_SUFFIX);
        try {
            Files.write(tmp, data);
            if (Files.size(tmp) != ENGINE_SIZE) {
                throw new IOException("引擎写入校验失败：" + ENGINE);
            }
            byte[] writtenWords = new byte[expectedWords.length];
            byte[] writtenHash = new byte[HASH_SIZE];
            try (RandomAccessFile raf = new RandomAccessFile(tmp.toFile(), "r")) {
                raf.seek(PATCH_OFFSET);
                raf.readFully(writtenWords);
                raf.seek(HASH_OFFSET);
                raf.readFully(writtenHash);
            }
            if (!Arrays.equals(writtenWords, expectedWords) ||
                    !MessageDigest.isEqual(writtenHash, codeHash(tmp))) {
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
