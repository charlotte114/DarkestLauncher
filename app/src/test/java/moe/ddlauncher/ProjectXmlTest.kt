package moe.ddlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.ByteArrayOutputStream

class ProjectXmlTest {

    private fun titleOf(inner: String) = ProjectXml.meta("<project>$inner</project>").title

    @Test fun exactXmlTitleSupportsAttributesCDataAndNumericEntities() {
        assertEquals("Space Tag", titleOf("<Title >Space Tag</Title>"))
        assertEquals("Attr Title", titleOf("<Title lang=\"zh\">Attr Title</Title>"))
        assertEquals("CD Title & Co", titleOf("<Title><![CDATA[CD Title & Co]]></Title>"))
        assertEquals("Num Entity 中", titleOf("<Title>Num&#32;Entity&#32;&#x4E2D;</Title>"))
        // 不能二次反转义：&amp;lt; 在 XML 里就是字面 "&lt;"
        assertEquals("A &lt; B", titleOf("<Title>A &amp;lt; B</Title>"))
        assertEquals("Keep  spaces  ", titleOf("<Title>Keep  spaces  </Title>"))
        assertEquals("\nline", titleOf("<Title>\r\nline</Title>"))
    }

    @Test fun titleNormalizesLiteralLineEndingsButPreservesCharacterReferences() {
        val title = titleOf("<Title> \tA\rB\r\nC&#13;D&#xD;&#10; </Title>")
        assertEquals(" \tA\nB\nC\rD\r\n ", title)
    }

    @Test fun repeatedTagsCombineInOrderWhileOtherFieldsKeepFirstValue() {
        val xml = """<project>
            <Title> First </Title><Language>english</Language>
            <Tags/>
            <Tags> Hero, A &amp; B; Hero </Tags>
            <Other><Tags>Nested</Tags></Other>
            <Tags lang="zh"><![CDATA[地图 & 城镇]]>; A &#38; B, , ${"x".repeat(48)}</Tags>
            <Title>Second</Title><Language>french</Language>
        </project>"""
        val meta = ProjectXml.meta(xml)
        assertEquals(listOf("Hero", "A & B", "地图 & 城镇"), meta.tags)
        assertEquals(" First ", meta.title)
        assertEquals("english", meta.language)
    }

    @Test fun truncatedTagsKeepOnlyPreviouslyClosedBlocks() {
        val xml = "<project><Tags>First</Tags><Tags>Second</Tags><Tags>Third, Fourth"
        assertEquals(listOf("First", "Second"), ProjectXml.meta(xml).tags)
    }

    @Test fun firstTitleWinsAndUnclosedTitleIsNotHalfMatched() {
        assertEquals("First", titleOf("<Title>First</Title><Title>Second</Title>"))
        assertEquals("unclosed", ProjectXml.meta("<project><Title>unclosed</Title>").title)
        assertEquals("", ProjectXml.meta("<project><Title>broken").title)
    }

    @Test fun emptyOrMissingTitleStaysEmptyNotFolderFallback() {
        assertEquals("", titleOf("<Title></Title>"))
        assertEquals("", titleOf("<Title/>"))
        assertEquals("", titleOf("<Tags>x</Tags>"))
    }

    @Test fun projectXmlDoesNotExpandExternalEntities() {
        val xml = "<!DOCTYPE project [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>" +
            "<project><Title>&xxe;</Title></project>"
        val title = ProjectXml.meta(xml).title
        assertFalse(title.contains("root:"))
    }

    @Test fun readTextHandlesBomAndNoBomUtf16BeAndLe() {
        val xml = "<project><Title>Test 汉</Title></project>"
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + xml.toByteArray(Charsets.UTF_8)
        assertEquals(xml, ProjectXml.readText(utf8Bom))

        val leBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + xml.toByteArray(Charsets.UTF_16LE)
        assertEquals(xml, ProjectXml.readText(leBom))

        val beBom = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + xml.toByteArray(Charsets.UTF_16BE)
        assertEquals(xml, ProjectXml.readText(beBom))

        val leNoBom = xml.toByteArray(Charsets.UTF_16LE)
        assertEquals(xml, ProjectXml.readText(leNoBom))

        val beNoBom = xml.toByteArray(Charsets.UTF_16BE)
        assertEquals(xml, ProjectXml.readText(beNoBom))
        assertEquals("Test 汉", ProjectXml.meta(ProjectXml.readText(beNoBom)).title)
    }
}
