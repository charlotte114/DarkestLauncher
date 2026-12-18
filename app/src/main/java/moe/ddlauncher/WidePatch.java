package moe.ddlauncher;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * 读取 APK 内随启动器签名的双向差异表。只对本次导入的 nx 目录生效。
 * 表里同时保存原值和新值，所以关闭时不用保留一份完整引擎，也不用再读原 APK。
 * 路径和偏移只能来自启动器 assets，不能从外部数据包或 mod 加载这张表。
 */
final class WidePatch {
    private static final class Edit {
        final int offset;
        final byte[] original, wide;

        Edit(String row, boolean binary) {
            String[] parts = row.split(" ");
            offset = Integer.decode(parts[0]);
            original = bytes(parts[1], binary);
            wide = bytes(parts[2], binary);
        }

        // main 列的是原始字节（已经是小端序），布局列的是原文件里的十进制文本。
        // 例如 241.5 必须写成五个 ASCII 字节，不能按浮点数写入或重排整份配置。
        private static byte[] bytes(String value, boolean binary) {
            if (!binary) return value.getBytes(StandardCharsets.US_ASCII);
            byte[] result = new byte[value.length() / 2];
            for (int i = 0; i < result.length; i++) {
                result[i] = (byte) Integer.parseInt(value.substring(2 * i, 2 * i + 2), 16);
            }
            return result;
        }
    }

    private static final class Target {
        final String name, original, wide;
        final List<Edit> changes = new ArrayList<>();

        Target(String header) {
            String[] parts = header.substring(1).split(" ");
            name = parts[0];
            original = parts[1];
            wide = parts[2];
        }

        byte[] convert(byte[] input, boolean enable) throws IOException {
            // 偏移一律以原版文件为准。布局里 960 → 1201.5 会让后面的字节右移三位。
            // 正向转换时 src 指向原版，反向时 dst 才指向原版。反向也按 src 算就会错位。
            int delta = 0;
            for (Edit edit : changes) delta += edit.wide.length - edit.original.length;
            byte[] output = new byte[input.length + (enable ? delta : -delta)];
            int src = 0, dst = 0;
            for (Edit edit : changes) {
                int unchanged = edit.offset - (enable ? src : dst);
                System.arraycopy(input, src, output, dst, unchanged);
                src += unchanged + (enable ? edit.original : edit.wide).length;
                dst += unchanged;
                byte[] replacement = enable ? edit.wide : edit.original;
                System.arraycopy(replacement, 0, output, dst, replacement.length);
                dst += replacement.length;
            }
            System.arraycopy(input, src, output, dst, input.length - src);
            if (!sha256(output).equals(enable ? wide : original)) {
                throw new IOException("宽屏补丁校验失败：" + name);
            }
            return output;
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            StringBuilder hex = new StringBuilder(64);
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
                hex.append(Character.forDigit((b >> 4) & 15, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static void apply(File root, InputStream patch, boolean enable, Runnable beforeCommit)
            throws IOException {
        List<Target> files = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(patch, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("@")) files.add(new Target(line));
                else {
                    Target target = files.get(files.size() - 1);
                    target.changes.add(new Edit(line, target.name.equals("exefs/main")));
                }
            }
        }
        // 1 个引擎和 20 个布局是一套。遗漏 overlay 下的同名布局时，加载覆盖层
        // 的界面仍可能读取旧坐标，导致文字和按钮偏左。
        if (files.size() != 21) throw new IOException("宽屏补丁不完整");
        List<Path> staged = new ArrayList<>();
        List<Path> destinations = new ArrayList<>();
        try {
            for (Target target : files) {
                File file = new File(root, target.name);
                if (!file.isFile() || file.length() > 20 * 1024 * 1024) {
                    throw new IOException("未找到匹配的 2.2.1 文件：" + target.name);
                }
                byte[] input = Files.readAllBytes(file.toPath());
                String hash = sha256(input);
                // 同版本也可能有用户改过的布局。只接受原版或已验证的宽屏版，任何
                // 其他内容都在替换首个文件之前报错，不强行套用字节偏移。
                if (hash.equals(enable ? target.wide : target.original)) continue;
                if (!hash.equals(enable ? target.original : target.wide)) {
                    throw new IOException("版本不符或文件已修改，已保留原文件：" + target.name);
                }
                byte[] output = target.convert(input, enable);
                // 暂存到目标的同一目录，跨文件系统移动无法保证原子性。固定临时文件名
                // 允许在进程意外退出后重用这份空间，避免每次重试多留一份引擎。
                Path tmp = file.toPath().resolveSibling("." + file.getName() + ".ddwide.tmp");
                staged.add(tmp);
                destinations.add(file.toPath());
                Files.write(tmp, output);
            }
            // 所有文件均校验通过后才替换。每次重试都能识别原版和宽屏版混合的中断状态。
            if (!staged.isEmpty()) beforeCommit.run();
            for (int i = 0; i < staged.size(); i++) {
                Files.move(staged.get(i), destinations.get(i),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            for (Path tmp : staged) Files.deleteIfExists(tmp);
        }
    }
}
