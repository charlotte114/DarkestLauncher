package moe.ddlauncher;

import static org.junit.Assert.*;

import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;

public class PictureSnapshotTest {
    private static byte[] hash(byte[] value) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(value);
    }

    private static String hex(byte[] value) {
        return java.util.HexFormat.of().formatHex(value);
    }

    private static String picture(byte[] value) throws Exception { return hex(hash(value)); }


    @Test
    public void noImageIsTrustedBeforeCurrentRunWroteIt() throws Exception {
        File root = Files.createTempDirectory("dd-picture-test").toFile();
        byte[] bytes = Files.readAllBytes(new File("src/main/assets/widescreen.patch").toPath());
        PictureSnapshot.INSTANCE.endInspection();
        assertFalse(PictureSnapshot.INSTANCE.matches(root, bytes, new WideGeometry(2400, 1080),
                Collections.emptySet(), TextureReadLimit.STOCK, null, null));
    }

    @Test
    public void candidateDependsOnTheExactResourceContent() throws Exception {
        File root = Files.createTempDirectory("dd-picture-test").toFile();
        byte[] bytes = Files.readAllBytes(new File("src/main/assets/widescreen.patch").toPath());
        PictureSnapshot.INSTANCE.endInspection();
        PictureSnapshot.INSTANCE.writeFinished(root, null, TextureReadLimit.STOCK, null, null, Collections.emptySet(), bytes);
        assertFalse(PictureSnapshot.INSTANCE.matches(root, bytes, new WideGeometry(2400, 1080),
                Collections.emptySet(), TextureReadLimit.STOCK, null, null));
    }

    @Test
    public void checksumDoesNotTrustStalePatchBytesOrChangedGeometry() throws Exception {
        File root = Files.createTempDirectory("dd-picture-test").toFile();
        byte[] bytes = Files.readAllBytes(new File("src/main/assets/widescreen.patch").toPath());
        Set<String> known = Collections.singleton("assets/test:" + picture(bytes));
        WideGeometry wide = new WideGeometry(2400, 1080);
        PictureSnapshot.INSTANCE.endInspection();
        assertEquals("1760x792", wide.layer());
        assertTrue(wide.profile().startsWith("v14:"));
        PictureSnapshot.INSTANCE.writeFinished(root, wide, TextureReadLimit.STOCK, wide.profile(), wide.layer(), known, bytes);
        assertTrue(PictureSnapshot.INSTANCE.matches(root, bytes, wide, known,
                TextureReadLimit.STOCK, wide.profile(), wide.layer()));
        assertFalse(PictureSnapshot.INSTANCE.matches(root, bytes, wide, known,
                TextureReadLimit.STOCK, wide.profile().replace("v14:", "v13:"), wide.layer()));
        assertFalse(PictureSnapshot.INSTANCE.matches(root, bytes, wide, known,
                TextureReadLimit.STOCK, wide.profile(), "1760x794"));
        bytes[0] ^= 1;
        assertFalse(PictureSnapshot.INSTANCE.matches(root, bytes, wide, known,
                TextureReadLimit.STOCK, wide.profile(), wide.layer()));
        PictureSnapshot.INSTANCE.endInspection();
    }

    @Test
    public void sameCanvasDifferentPhysicalAspectIsNotTheSameVerificationKey() throws Exception {
        WideGeometry a = new WideGeometry(2400, 1080);
        WideGeometry b = new WideGeometry(3840, 1728); // 同为 20:9，取偶后的绘制层相同。
        assertEquals(a.layerW, b.layerW);
        assertEquals(a.layerH, b.layerH);
        assertEquals(a.canvas, b.canvas, 0f);
        assertNotEquals(GeometryKey.INSTANCE.geometry(a.displayW, a.displayH, TextureReadLimit.STOCK), GeometryKey.INSTANCE.geometry(b.displayW, b.displayH, TextureReadLimit.STOCK));
    }
}
