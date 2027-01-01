package moe.ddlauncher

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

/**
 * Darkest Dungeon 的 project.xml 读写。
 *
 * 游戏 native 端用真正的 XML 解析器读取 `<Title>` 并原样登记为 MOD name（`strlcpy(..., 128)`），
 * 所以这里用标准 SAX XML 解析器取字段：支持 `<Title >`、标签属性、CDATA、数字字符引用（`&#32;` 等）、
 * 命名实体，按 XML 规范做 EOL 归一化（`\r\n`/`\r` → `\n`）且 `<Title>` 不 trim。
 *
 * 容错：MOD 清单有时被截断。SAX 遇到未闭合尾部标签抛异常时，**保留此前已闭合读出的字段**
 * （例如 `<Title>` 已闭合、后面的 `<ItemDescription>` 截断），未闭合字段留空，绝不抛异常打断扫描。
 */
object ProjectXml {

    private val FIELD_TAGS = setOf(
        "Title", "Language", "ItemDescriptionShort", "PreviewIconFile",
        "VersionMajor", "VersionMinor", "PublishedFileId", "Tags", "ItemDescription",
    )

    data class Meta(
        val title: String = "",
        val version: String = "",
        val workshopId: String = "",
        val language: String = "",
        val tags: List<String> = emptyList(),
        val description: String = "",
        val previewIcon: String? = null,
        val raw: String = "",
    )

    /** 读文本：兼容 UTF-8（含 BOM）、UTF-16LE/BE（含 BOM 或可由 NUL 分布判断的无 BOM） */
    fun readText(file: File): String = readText(file.readBytes())

    fun readText(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            if (b0 == 0xEF && b1 == 0xBB && bytes.size >= 3) {
                return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            }
        }
        val sample = minOf(bytes.size, 128)
        val zeros = bytes.take(sample).count { it == 0.toByte() }
        if (zeros > 8) {
            // ASCII 字符在 UTF-16LE 里零字节在奇数位（高字节），在 UTF-16BE 里零字节在偶数位
            var evenZeros = 0
            var oddZeros = 0
            for (i in 0 until sample step 2) if (bytes[i] == 0.toByte()) evenZeros++
            for (i in 1 until sample step 2) if (bytes[i] == 0.toByte()) oddZeros++
            return if (evenZeros > oddZeros) String(bytes, Charsets.UTF_16BE) else String(bytes, Charsets.UTF_16LE)
        }
        return String(bytes, Charsets.UTF_8)
    }

    fun meta(text: String): Meta {
        val tagBlocks = mutableListOf<String>()
        val fields = parseClosedFields(text, tagBlocks)

        val major = fields["VersionMajor"].orEmpty().trim()
        val minor = fields["VersionMinor"].orEmpty().trim()
        val version = when {
            major.isNotEmpty() && minor.isNotEmpty() -> "$major.$minor"
            major.isNotEmpty() -> major
            else -> ""
        }

        val icon = fields["PreviewIconFile"].orEmpty().trim().takeIf { it.isNotEmpty() }

        val tags = tagBlocks
            .flatMap { it.split(',', ';') }
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length < 48 }
            .distinct()

        return Meta(
            // SAX 已归一化原文换行，保留标题空白和 &#13; 引用的回车。
            title = fields["Title"].orEmpty(),
            version = version,
            workshopId = fields["PublishedFileId"].orEmpty().trim().takeUnless { it.isEmpty() || it == "0" } ?: "",
            language = fields["Language"].orEmpty().trim(),
            tags = tags,
            description = fields["ItemDescription"].orEmpty().trim(),
            previewIcon = icon,
            raw = text,
        )
    }

    /** 只读 `<project>` 下已闭合的直接子元素。收集所有 `<Tags>`，其他字段只取首个。 */
    private fun parseClosedFields(text: String, tagBlocks: MutableList<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        try {
            val factory = SAXParserFactory.newInstance().apply {
                isNamespaceAware = false
                // Android 部分 SAXParserFactory 实现未覆写 setXIncludeAware（抛 UnsupportedOperationException），
                // 必须单独兜底，不能让它中断整个解析导致所有字段读成空。
                runCatching { isXIncludeAware = false }
            }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            val parser = factory.newSAXParser()
            val handler = object : DefaultHandler() {
                private var depth = 0
                private var rootProject = false
                private var activeTag: String? = null
                private val activeText = StringBuilder()

                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                    depth++
                    val tag = qName.takeIf { !it.isNullOrEmpty() } ?: localName.orEmpty()
                    if (depth == 1) {
                        rootProject = tag == "project"
                    } else if (depth == 2 && rootProject && tag in FIELD_TAGS && tag !in out && activeTag == null) {
                        activeTag = tag
                        activeText.setLength(0)
                    }
                }

                override fun characters(ch: CharArray?, start: Int, length: Int) {
                    if (activeTag != null && ch != null && start >= 0 && length > 0 && start + length <= ch.size) {
                        activeText.append(ch, start, length)
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val tag = qName.takeIf { !it.isNullOrEmpty() } ?: localName.orEmpty()
                    if (depth == 2 && activeTag != null && tag == activeTag) {
                        if (tag == "Tags") tagBlocks.add(activeText.toString())
                        else out[tag] = activeText.toString()
                        activeTag = null
                    }
                    if (depth > 0) depth--
                }
            }
            parser.parse(InputSource(StringReader(text)), handler)
        } catch (_: Exception) {
            // 截断/不完整的 XML：返回异常发生前已闭合字段即可
        }
        return out
    }

    /** 缺 project.xml 的 mod 由启动器补一个，字段与移植层自己生成的完全一致，保证被识别 */
    fun template(title: String): String {
        val t = title
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        return """<?xml version="1.0" encoding="utf-8"?>
<project>
    <PreviewIconFile>preview_icon.png</PreviewIconFile>
    <ItemDescriptionShort></ItemDescriptionShort>
    <ModDataPath></ModDataPath>
    <Title>$t</Title>
    <Language>english</Language>
    <UpdateDetails></UpdateDetails>
    <Visibility>private</Visibility>
    <UploadMode>dont_submit</UploadMode>
    <VersionMajor>1</VersionMajor>
    <VersionMinor>0</VersionMinor>
    <TargetBuild>0</TargetBuild>
    <Tags></Tags>
    <ItemDescription></ItemDescription>
    <PublishedFileId></PublishedFileId>
</project>
"""
    }
}
