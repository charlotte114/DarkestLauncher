package moe.ddlauncher;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 只从启动器签名的 assets 读取差异表。动态宽度无法预先列出所有输出的哈希，
 * 所以同时校验原包指纹、上次实际生成的指纹和反向恢复后的原包指纹。
 * 手机切换分辨率时先在内存中还原，再按新比例计算，避免多次叠加同一组偏移。
 */
final class WidePatch {
    private static final class Edit {
        final int offset;
        final byte[] original;
        final String rule;

        Edit(String row, boolean binary) {
            String[] parts = row.split(" ");
            offset = Integer.decode(parts[0]);
            original = binary ? hexBytes(parts[1]) : parts[1].getBytes(StandardCharsets.US_ASCII);
            rule = parts[2];
        }

        static byte[] hexBytes(String value) {
            byte[] result = new byte[value.length() / 2];
            for (int i = 0; i < result.length; i++) {
                result[i] = (byte) Integer.parseInt(value.substring(2 * i, 2 * i + 2), 16);
            }
            return result;
        }
    }

    private static final class Target {
        final String name, original, legacy;
        final boolean binary;
        final List<Edit> changes = new ArrayList<>();

        Target(String header) {
            String[] parts = header.substring(1).split(" ");
            name = parts[0];
            original = parts[1];
            legacy = parts[2]; // #4 已写入的文件没有动态版的本地记录。
            binary = name.equals("exefs/main");
        }

        // main 只做等长替换。直接在已校验的内存副本上处理，换比例时避免同时保留
        // 旧版、原版和新版三份 18 MB 的数组。传入 null 表示按差异表恢复原值。
        private byte[] engine(byte[] data, WideGeometry geometry) throws IOException {
            for (Edit edit : changes) {
                byte[] value = edit.original;
                if (geometry != null) {
                    if (edit.rule.equals("$codeHash")) continue;
                    value = edit.rule.startsWith("$")
                            ? geometry.instruction(edit.rule.substring(1)) : Edit.hexBytes(edit.rule);
                }
                if (value.length != edit.original.length) throw new IOException("引擎指令长度不符");
                System.arraycopy(value, 0, data, edit.offset, value.length);
            }
            if (geometry != null) {
                // 2.2.1 未压缩代码段从文件偏移 0x108 开始，不含 NSO 头及后面的资源段。
                MessageDigest digest = sha256();
                digest.update(data, 0x108, 0xe67038 - 0x108);
                System.arraycopy(digest.digest(), 0, data, 0xa0, 32);
            }
            return data;
        }

        private byte[] layout(byte[] input, WideGeometry geometry) throws IOException {
            // 表中偏移始终相对原版。反向时输出才是原版，要用它的长度定位下一个数字。
            // 数字可能从 960 变成 1201.5，也可能变短。只读到数字结束，保留空白和换行。
            ByteArrayOutputStream out = new ByteArrayOutputStream(input.length);
            int src = 0;
            for (Edit edit : changes) {
                int unchanged = edit.offset - (geometry == null ? out.size() : src);
                if (unchanged < 0 || src + unchanged >= input.length) throw new IOException("布局偏移不符：" + name);
                out.write(input, src, unchanged);
                src += unchanged;
                if (geometry == null) {
                    while (src < input.length) {
                        byte c = input[src];
                        if (c != '-' && c != '.' && (c < '0' || c > '9')) break;
                        src++;
                    }
                    out.write(edit.original);
                } else {
                    String value = new String(edit.original, StandardCharsets.US_ASCII);
                    out.write(geometry.layout(edit.rule, value));
                    src += edit.original.length;
                }
            }
            out.write(input, src, input.length - src);
            return out.toByteArray();
        }

        byte[] convert(byte[] input, WideGeometry geometry) throws IOException {
            return binary ? engine(input, geometry) : layout(input, geometry);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static String hash(byte[] data) {
        StringBuilder hex = new StringBuilder(64);
        for (byte b : sha256().digest(data)) {
            hex.append(Character.forDigit((b >> 4) & 15, 16));
            hex.append(Character.forDigit(b & 15, 16));
        }
        return hex.toString();
    }

    static Set<String> apply(File root, InputStream patch, WideGeometry desired,
                             Set<String> known, boolean sameProfile,
                             Consumer<Set<String>> beforeCommit) throws IOException {
        List<Target> files = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(patch, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("@")) files.add(new Target(line));
                else {
                    Target target = files.get(files.size() - 1);
                    target.changes.add(new Edit(line, target.binary));
                }
            }
        }
        // 1 个引擎和 20 个布局是一套。遗漏 overlay 会让部分界面仍然读取旧坐标。
        if (files.size() != 21) throw new IOException("宽屏补丁不完整");
        List<Path> staged = new ArrayList<>();
        List<Path> destinations = new ArrayList<>();
        Set<String> current = new HashSet<>();
        Set<String> next = new HashSet<>();
        try {
            for (Target target : files) {
                File file = new File(root, target.name);
                if (!file.isFile() || file.length() > 20 * 1024 * 1024) {
                    throw new IOException("未找到匹配的 2.2.1 文件：" + target.name);
                }
                byte[] data = Files.readAllBytes(file.toPath());
                String inputHash = hash(data);
                String key = target.name + ":" + inputHash;
                if (!target.original.equals(inputHash)) {
                    // 仅路径和 SHA-256 同时匹配才允许反向处理，绝不从未知文件推测原值。
                    if (!target.legacy.equals(inputHash) && !known.contains(key)) {
                        throw new IOException("版本不符或文件已修改，已保留原文件：" + target.name);
                    }
                    current.add(key);
                    if (sameProfile && desired != null && known.contains(key)) {
                        next.add(key);
                        continue;
                    }
                    data = target.convert(data, null);
                    if (!target.original.equals(hash(data))) {
                        throw new IOException("无法还原原版文件：" + target.name);
                    }
                }
                if (desired != null) data = target.convert(data, desired);
                String outputHash = desired == null ? target.original : hash(data);
                if (desired != null) next.add(target.name + ":" + outputHash);
                if (inputHash.equals(outputHash)) continue;

                // 同一目录内才可以原子替换。先写临时文件，所有目标通过后再换入。
                Path tmp = file.toPath().resolveSibling("." + file.getName() + ".ddwide.tmp");
                staged.add(tmp);
                destinations.add(file.toPath());
                Files.write(tmp, data);
                if (!outputHash.equals(hash(Files.readAllBytes(tmp)))) {
                    throw new IOException("写入校验失败：" + target.name);
                }
            }
            if (!staged.isEmpty()) {
                // 中途退出后磁盘可能混有前后两种比例。只记录本轮实际读到和即将写入的
                // 两组指纹。即使再次中断或用户关闭开关，下一次也能安全地从原始值重算。
                current.addAll(next);
                beforeCommit.accept(current);
            }
            for (int i = 0; i < staged.size(); i++) {
                Files.move(staged.get(i), destinations.get(i),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
            return next;
        } finally {
            for (Path tmp : staged) Files.deleteIfExists(tmp);
        }
    }
}
