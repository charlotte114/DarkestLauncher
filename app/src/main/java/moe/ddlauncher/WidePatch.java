package moe.ddlauncher;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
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
import java.util.Arrays;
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
    private static final String ATTACK_OVERLAY = "romfs/fx/attack_overlay/attack_overlay.sprite.skel";
    private static final int LAYOUT_COUNT = 22;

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

        byte[] instruction(WideGeometry geometry) {
            return rule.startsWith("$") ? geometry.instruction(rule.substring(1)) : hexBytes(rule);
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
        final boolean engine, overlay;
        final List<Edit> changes = new ArrayList<>();

        Target(String header) {
            String[] parts = header.substring(1).split(" ");
            name = parts[0];
            original = parts[1];
            legacy = parts[2]; // #4 已写入的文件没有动态版的本地记录。
            engine = name.equals("exefs/main");
            overlay = name.equals(ATTACK_OVERLAY);
        }

        // main 只做等长替换。直接在已校验的内存副本上处理，换比例时避免同时保留
        // 旧版、原版和新版三份 18 MB 的数组。宽屏和读取容量必须先一起还原，再按需重算。
        private byte[] fixedSize(byte[] data, WideGeometry geometry, int textureMiB) throws IOException {
            if (engine) TextureReadLimit.patch(data, textureMiB);
            for (Edit edit : changes) {
                byte[] value = edit.original;
                if (geometry != null) {
                    if (edit.rule.equals("$codeHash")) continue;
                    value = edit.instruction(geometry);
                }
                if (value.length != edit.original.length || edit.offset < 0 || edit.offset > data.length - value.length)
                    throw new IOException("二进制补丁长度或位置不符：" + name);
                System.arraycopy(value, 0, data, edit.offset, value.length);
            }
            if (engine && (geometry != null || textureMiB != TextureReadLimit.STOCK)) {
                // 2.2.1 未压缩代码段从文件偏移 0x108 开始，不含 NSO 头及后面的资源段。
                MessageDigest digest = sha256();
                digest.update(data, 0x108, 0xe67038 - 0x108);
                System.arraycopy(digest.digest(), 0, data, 0xa0, 32);
            }
            return data;
        }

        // 2.2.1 按 filelist.csv 记录的字节数读取布局。比如确认框的 X 从 960 变成
        // 1201.5 后，文件由 449 变为 452 字节，末尾 selected_overlay_offset 的 -23
        // 就读不到了。文字和热区仍对齐，只有高亮下移。不能靠挪文字或改触控来补偿。
        //
        // 只使用已校验的原版布局中可逆的空白。除下面的特例外均用 CRLF，改一处为 LF
        // 可省一字节。唯一的 LF 文件有 19 行以四个空格加点开头，没有三空格加点的行，
        // 因此可以把部分四空格缩成三个。用单字节映射，其他字节（包括非 ASCII）原样保留。
        private boolean usesLfOnly() {
            return name.equals("overlay/fe_flow/fe_flow.layout.darkest");
        }

        private byte[] fitLayout(byte[] edited, int size) throws IOException {
            if (edited.length == size) return edited;
            StringBuilder text = new StringBuilder(new String(edited, StandardCharsets.ISO_8859_1));
            String gap = usesLfOnly() ? "\n    ." : "\r\n";
            int from = 0;
            while (text.length() > size) {
                int at = text.indexOf(gap, from);
                if (at < 0) throw new IOException("布局没有足够的可用空白：" + name);
                text.deleteCharAt(usesLfOnly() ? at + 1 : at);
                from = at + 1;
            }
            // 小幅加宽时，954.0 等数字取整后反而更短。原版文件均不以空格结尾。
            while (text.length() < size) text.append(' ');
            return text.toString().getBytes(StandardCharsets.ISO_8859_1);
        }

        private byte[] restoreSpacing(byte[] input) {
            String text = new String(input, StandardCharsets.ISO_8859_1);
            int end = text.length();
            while (end > 0 && text.charAt(end - 1) == ' ') end--;
            text = text.substring(0, end);
            // 先统一换行再补回 CR，防止重复添加。旧版只改过坐标，规范化后原文不变。
            text = usesLfOnly() ? text.replace("\n   .", "\n    .")
                    : text.replace("\r\n", "\n").replace("\n", "\r\n");
            return text.getBytes(StandardCharsets.ISO_8859_1);
        }

        private byte[] layout(byte[] input, WideGeometry geometry) throws IOException {
            // 压缩空白会改变后面所有字节偏移。还原时必须先恢复空白再定位数字，
            // 写入时则在所有坐标替换结束后才配平长度。原版 SHA-256 仍由 apply 校验。
            if (geometry == null) input = restoreSpacing(input);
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
            byte[] result = out.toByteArray();
            return geometry == null ? result : fitLayout(result, input.length);
        }

        byte[] convert(byte[] input, WideGeometry geometry, int textureMiB) throws IOException {
            return engine || overlay ? fixedSize(input, geometry, textureMiB) : layout(input, geometry);
        }

        // 反向转换会丢弃坐标和部分空白。指纹记录丢失时，还要按当前比例重算并逐字节核对。
        boolean matchesLayout(byte[] disk, WideGeometry desired) {
            if (engine || overlay || desired == null) return false;
            try {
                byte[] stock = layout(disk, null);
                return original.equals(hash(stock)) && Arrays.equals(disk, layout(stock, desired));
            } catch (IOException e) {
                return false;
            }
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

    private static final java.util.Map<String, byte[]> patchAssets = new java.util.concurrent.ConcurrentHashMap<>();
    static byte[] patchSnapshot(InputStream input) throws IOException {
        byte[] data = input.readAllBytes();
        String sum = hash(data);
        byte[] cached = patchAssets.get(sum);
        if (cached != null && Arrays.equals(cached, data)) return cached;
        patchAssets.put(sum, data);
        return data;
    }
    static InputStream patchStream(byte[] bytes) { return new ByteArrayInputStream(bytes); }

    static Set<String> apply(File root, InputStream patch, WideGeometry desired,
                             int textureMiB, boolean wasWide, Set<String> known, boolean sameProfile,
                             Consumer<Set<String>> beforeCommit) throws IOException {
        byte[] originalTable = patch.readAllBytes();
        if (root != null && desired != null && sameProfile && textureMiB == TextureReadLimit.STOCK) {
            if (reuseVerified(root, originalTable, desired, known, desired.profile(), desired.layer())) return known;
        }
        Set<String> next = applyTargets(root, readTargets(originalTable), desired, textureMiB, wasWide,
                known, sameProfile, beforeCommit);
        if (desired != null && textureMiB == TextureReadLimit.STOCK) {
            PictureSnapshot.INSTANCE.writeFinished(root, desired, textureMiB, desired.profile(),
                    desired.layer(), next, originalTable);
        }
        return next;
    }

    /** Check each actual file after this process completed and verified the same image. */
    static boolean reuseVerified(File root, byte[] patch, WideGeometry geometry, Set<String> known,
                                 String profile, String layer) throws IOException {
        if (!PictureSnapshot.INSTANCE.matches(root, patch, geometry, known, TextureReadLimit.STOCK, profile, layer)) return false;
        List<Target> targets = readTargets(patch);
        if (known.size() != targets.size()) return false;
        for (Target target : targets) {
            File file = new File(root, target.name);
            if (!file.isFile() || file.length() > 20 * 1024 * 1024) return false;
            byte[] disk = Files.readAllBytes(file.toPath());
            if (target.engine && !FeaturePatch.restoreCurrentImage(disk)) return false;
            if (!known.contains(target.name + ":" + hash(disk))) return false;
        }
        return true;
    }

    // 侧栏启动时只读校验。必须整套指令都与当前屏幕计算结果一致，不能直接覆盖未知字节再验原版。
    static boolean restoreBattleImage(byte[] image, byte[] patch, WideGeometry geometry) throws IOException {
        List<Target> files = readTargets(patch);
        if (files.isEmpty() || !files.get(0).name.equals("exefs/main")) return false;
        for (Edit edit : files.get(0).changes) {
            if (edit.offset < 0 || edit.offset > image.length - edit.original.length) return false;
            // 功能补丁和贴图容量已还原，原始代码段摘要随宽屏指令一并恢复。
            // 磁盘上的代码段摘要由 FeaturePatch 预先核对，最后仍校验整个原版文件。
            if (!edit.rule.equals("$codeHash")) {
                byte[] expected = edit.instruction(geometry);
                if (expected.length != edit.original.length) return false;
                for (int i = 0; i < expected.length; i++) {
                    if (image[edit.offset + i] != expected[i]) return false;
                }
            }
            System.arraycopy(edit.original, 0, image, edit.offset, edit.original.length);
        }
        return true;
    }

    private static List<Target> readTargets(byte[] patch) throws IOException {
        List<Target> out = new ArrayList<>();
        try (var r = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(patch), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("@")) out.add(new Target(line));
                else if (out.isEmpty()) throw new IOException("宽屏补丁缺少文件头");
                else {
                    Target target = out.get(out.size() - 1);
                    target.changes.add(new Edit(line, target.engine || target.overlay));
                }
            }
        }
        // 引擎、22 个布局和一个战斗叠加动画。所有读写路径使用同一张表。
        if (out.size() != LAYOUT_COUNT + 2 || !out.get(0).engine || !out.get(out.size() - 1).overlay ||
                out.stream().anyMatch(t -> t.changes.isEmpty()) ||
                out.stream().map(t -> t.name).distinct().count() != out.size()) {
            throw new IOException("宽屏补丁不完整");
        }
        return out;
    }

    private static Set<String> applyTargets(File root, List<Target> files, WideGeometry desired,
                                            int textureMiB, boolean wasWide, Set<String> known, boolean sameProfile,
                                            Consumer<Set<String>> beforeCommit) throws IOException {
        List<Path> staged = new ArrayList<>();
        List<Path> destinations = new ArrayList<>();
        List<RepairTarget> errors = new ArrayList<>();
        Set<String> current = new HashSet<>();
        Set<String> next = new HashSet<>();
        try {
            for (Target target : files) {
                // 普通模式只调整贴图读取容量时，不读取或覆盖玩家自定义的布局。
                if (!target.engine && desired == null && !wasWide) continue;
                boolean active = desired != null || (target.engine && textureMiB != TextureReadLimit.STOCK);
                File file = new File(root, target.name);
                // 可选美术资源只处理原版和本机已知输出，缺失或自定义时沿用玩家的版本。
                if (target.overlay && (!file.isFile() || file.length() != 2294)) continue;
                if (!file.exists()) {
                    errors.add(new RepairTarget(target.name, target.original, null));
                    continue;
                }
                if (!file.isFile() || file.length() > 20 * 1024 * 1024) {
                    throw new IOException("未找到匹配的 2.2.1 文件：" + target.name);
                }
                byte[] data = Files.readAllBytes(file.toPath());
                // 先在内存撤下已识别的功能层。宽屏指纹不匹配时，磁盘和修复备份必须仍是原来的成品。
                String diskHash = hash(data);
                String inputHash = target.engine && FeaturePatch.restoreForWide(data) ? hash(data) : diskHash;
                String key = target.name + ":" + inputHash;
                if (!target.original.equals(inputHash)) {
                    // 未记录的布局只能原样复用，不能据此改写自定义内容。
                    if (!target.legacy.equals(inputHash) && !known.contains(key)) {
                        if (target.overlay) continue;
                        if (target.matchesLayout(data, desired)) {
                            current.add(key);
                            next.add(key);
                        } else {
                            errors.add(new RepairTarget(target.name, target.original, diskHash));
                        }
                        continue;
                    }
                    current.add(key);
                    if (sameProfile && active && known.contains(key)) {
                        next.add(key);
                        continue;
                    }
                    try {
                        data = target.convert(data, null, TextureReadLimit.STOCK);
                    } catch (IOException | IllegalStateException e) {
                        data = null;
                    }
                    if (data == null || !target.original.equals(hash(data))) {
                        if (!target.overlay) errors.add(new RepairTarget(target.name, target.original, diskHash));
                        continue;
                    }
                }
                if (active) data = target.convert(data, desired, textureMiB);
                String outputHash = active ? hash(data) : target.original;
                if (active) next.add(target.name + ":" + outputHash);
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
            if (!errors.isEmpty()) {
                RepairTarget first = errors.get(0);
                if (errors.size() == 1 && first.getPath().equals("exefs/main") && first.getFingerprint() != null) {
                    throw new EngineMismatch("版本不符或文件已修改，已保留原文件：" + first.getPath(), first.getFingerprint());
                }
                String message = errors.size() == 1 ? "文件缺失或校验失败：" + first.getPath()
                        : "共 " + errors.size() + " 个文件缺失或校验失败，包括 " + first.getPath();
                throw new PatchMismatch(message, errors);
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
