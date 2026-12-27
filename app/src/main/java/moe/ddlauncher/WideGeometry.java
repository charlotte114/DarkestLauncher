package moe.ddlauncher;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** 一次启动只计算一套尺寸，供 Android 绘制层、引擎投影和布局共用。 */
public final class WideGeometry {
    final int layerW, layerH;
    final int displayW, displayH;
    final float canvas;
    private final int width;
    private final int extra, margin, loadY;
    private final double scale;

    static boolean supports(int w, int h) {
        // 原版已覆盖 16:9。窄屏要处理纵向布局，不能把横向差值当成负数套用。
        // 2.4 是启动器 Manifest 的 maxAspectRatio，超过后系统可能另行限制窗口。
        return h > 0 && w * 9L > h * 16L && w * 5L <= h * 12L;
    }

    public WideGeometry(int w, int h) {
        if (!supports(w, h)) throw new IllegalArgumentException("不支持的宽高比");
        displayW = w;
        displayH = h;
        // 原运行时将宽高向下对齐到偶数，引擎又会把超过 1920 宽的目标退回 16:9。
        // 在 800 高附近找最接近屏幕比例的偶数对。误差相同优先靠近 800，避免
        // 高分屏无谓增加渲染开销。比较交叉乘积，不依赖浮点数是否恰好相等。
        int bestW = 0, bestH = 0;
        long bestError = 0;
        for (int y = 720; y <= 900; y += 2) {
            int x = 2 * (int) Math.round(w * (double) y / (2 * h));
            // 普通 16:9 档位被取偶后，9w−16h 最大为 16，需与 LayerView 的判定一致。
            x = Math.max(x, 2 * ((16 * y + 16) / 18 + 1));
            if (x > 1920) continue;
            long error = Math.abs((long) x * h - (long) y * w);
            if (bestH == 0 || error * bestH < bestError * y ||
                    (error * bestH == bestError * y && Math.abs(y - 800) < Math.abs(bestH - 800))) {
                bestW = x;
                bestH = y;
                bestError = error;
            }
        }
        layerW = bestW;
        layerH = bestH;

        // View 最终占满物理屏幕。投影必须使用屏幕比例，不能从取偶后的中间层反推。
        // 例如 2400×1080 与 3200×1440 共用 2400 的画布，2670×1200 则为 2403。
        canvas = (float) (1080.0 * w / h);
        width = Math.round(canvas);
        extra = width - 1920;
        scale = canvas / 1920.0;
        loadY = (int) Math.round(540 * (1 - scale));
        // 以原版左右各 240、实测画布 2403 时各 183 为锚点，保持两侧对称。
        margin = 240 - (int) Math.round(extra * 57.0 / 483);
    }

    String layer() { return layerW + "x" + layerH; }

    String profile() {
        return "v14:" + GeometryKey.INSTANCE.geometry(displayW, displayH, TextureReadLimit.STOCK) + ":" + layer();
    }

    // 2.2.1 的三个攻击网格从原点向外延伸 959.49 到 960.50。用最短半径向下取整，
    // 同时覆盖取整布局中心到浮点画布两端的距离，镜像受击时左侧也不露缝。
    byte[] attackScaleX() {
        float center = width / 2f;
        float radius = Math.max(center, canvas - center);
        return ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putFloat(radius / 959f).array();
    }

    /** 只在最终写回布局时取整。半像素中心要保留，否则奇数宽度会偏半格。 */
    byte[] layout(String rule, String original) {
        double x = Double.parseDouble(original);
        double out;
        switch (rule) {
            // 只参与旧版还原。补给子项跟随父窗口，确认框高亮沿用原版相对偏移。
            // 这些值都不随画布宽度变化，写入时保留原文，避免改变长度或重复补偿。
            case "local": return original.getBytes(StandardCharsets.US_ASCII);
            case "center": out = x + extra / 2.0; break;
            case "right": out = x + extra; break;
            case "townWindow": out = x + townShift(840); break;
            // 副本角色面板在宽屏上仍停在左侧，可见中点约在 962（16:9 时接近画布正中）。
            // 按画布中点补位移；刚超过 16:9 时中点略偏右，不回退到左侧。
            case "raidCharacter": out = x + Math.max(0, width / 2f - 962); break;
            case "safeLeft": out = margin; break;
            case "safeRight": out = x + extra + 240 - margin; break;
            // 任务名的坐标是宽 220 的标签左侧。缩放标签中心后再减半宽。
            case "labelX": out = Math.rint((x + 110) * scale - 110); break;
            case "mapX": out = Math.rint(x * scale); break;
            case "mapY": out = Math.rint(Math.max(x - 52, x * scale + loadY)); break;
            default: throw new IllegalArgumentException("未知布局规则 " + rule);
        }
        return BigDecimal.valueOf(out).stripTrailingZeros().toPlainString().getBytes(StandardCharsets.US_ASCII);
    }

    // ARM64 的 MOVZ/MOVK 每条只能写 16 位立即数。两条配对时必须拆同一个 float，
    // 包括低 16 位，否则比如 2403 会被截成 2400，投影、居中和点击就会用不同的宽度。
    private static int mov(int reg, int value) {
        return 0x52800000 | (value & 0xffff) << 5 | reg;
    }

    private static int high(int reg, float value) {
        return mov(reg, Float.floatToIntBits(value) >>> 16) | 0x00200000;
    }

    private static int low(int reg, float value) {
        return mov(reg, Float.floatToIntBits(value)) | 0x20000000;
    }

    // 装饰贴图只有一条 MOVZ 的空间，取最近的可表示值。不要用这个近似值移动控件。
    private static int decoration(int reg, double value) {
        int bits = Float.floatToIntBits((float) value);
        return mov(reg, (bits + 0x8000) >>> 16) | 0x00200000;
    }

    // 小镇窗口原本为右侧名单留了位置，可见内容的中点不在画布中央。
    // 建筑和补给窗口约为 x=144..1536，角色详情约为 x=84..1556。按各自的可见中点
    // 计算位移，不能都加 extra / 2。屏幕刚超过 16:9 时，右侧没有足够的空位，
    // 窗口最多跟名单一起平移 extra，避免盖住头像或使关闭按钮无法点击。
    private float townShift(int originalCenter) {
        return Math.min(extra, width / 2f - originalCenter);
    }

    byte[] instruction(String rule) {
        int word;
        switch (rule) {
            // Spine 文件中的缩放为大端浮点数，不能用 NSO 的小端指令格式编码。
            case "attackScaleX": return attackScaleX();
            case "canvasHi": word = high(9, canvas); break;
            case "canvasLo": word = low(9, canvas); break;
            case "canvasInt": word = mov(4, width); break;
            case "layerW": word = mov(0, layerW); break;
            case "layerH": word = mov(1, layerH); break;
            // 以下常量由 LDR S 或 LDR W 读取，写入小端 float 原值，不能编码成 MOV 指令。
            case "backgroundScale": word = Float.floatToIntBits((float) scale); break;
            // 地牢有自己的透视相机。保持高度和纵向视角，横向投影系数乘原宽 / 实宽。
            case "raidScaleX": word = Float.floatToIntBits(1920f / canvas); break;
            case "rosterShift": word = Float.floatToIntBits(extra); break;
            case "centerShift": word = Float.floatToIntBits(extra / 2f); break;
            case "characterShift": word = Float.floatToIntBits(townShift(820)); break;
            // 城镇建筑和补给窗口的可见中心都在 840，共用同一套根窗口位移。
            case "buildingHi": word = high(8, townShift(840)); break;
            case "buildingLo": word = low(8, townShift(840)); break;
            // 标题图要保留城堡，沿用实测构图。在 16:9 一端，裁切量应收敛到零。
            case "titleY": word = decoration(10, -192.0 * extra / 483); break;
            case "loadY": word = high(9, loadY); break;
            case "logoHi": word = high(9, canvas / 2 - 11); break;
            case "logoLo": word = low(9, canvas / 2 - 11); break;
            case "canvasW8": word = mov(8, width); break;
            case "skyH": word = mov(8, (int) Math.round(1080 * scale)); break;
            // 两块装饰随面板内侧走。720 是面板宽度，236 和 11 为各自素材的锚点。
            case "trimRight": word = decoration(9, width - margin - 720 - 236); break;
            case "trimLeft": word = decoration(9, margin + 720 - 11); break;
            default: throw new IllegalArgumentException("未知绘制规则 " + rule);
        }
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(word).array();
    }

}
