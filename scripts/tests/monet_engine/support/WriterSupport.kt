package t.mma.hooks.items.monetengine.engine

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object MonetRuntimePackageWriter {
    sealed interface ColorValue {
        data class Reference(val id: Int) : ColorValue
        data class Literal(val argb: Int) : ColorValue
    }
    data class ColorTarget(val binding: MonetBinding, val light: ColorValue?, val night: ColorValue?)
    data class DrawableTarget(val binding: MonetBinding, val light: XmlNode, val night: XmlNode? = null)
    data class LayoutTarget(val layout: MonetLayout, val light: ColorValue, val night: ColorValue)
    data class XmlNode(val name: String, val attributes: List<XmlAttribute> = emptyList(), val children: List<XmlNode> = emptyList())
    data class XmlAttribute(val name: String, val id: Int, val value: XmlValue)
    sealed interface XmlValue {
        data class Reference(val id: Int) : XmlValue
        data class Color(val argb: Int) : XmlValue
        data class Dimension(val dp: kotlin.Float) : XmlValue
        data class Integer(val value: Int) : XmlValue
        data class Boolean(val value: kotlin.Boolean) : XmlValue
        data class Float(val value: kotlin.Float) : XmlValue
        data class String(val value: kotlin.String) : XmlValue
    }

    var writeCount = 0
    @Volatile var blockedPrefix: String? = null
    @Volatile var entered: CountDownLatch? = null
    @Volatile var release: CountDownLatch? = null
    fun write(output: File, typeNames: List<String>, colors: List<ColorTarget>, drawables: List<DrawableTarget>, pathPrefix: String,
              layouts: List<LayoutTarget> = emptyList()) {
        writeCount++
        if (pathPrefix == blockedPrefix) {
            entered?.countDown()
            check(release?.await(10, TimeUnit.SECONDS) == true) { "blocked table build timed out" }
        }
        output.parentFile?.mkdirs()
        ZipOutputStream(output.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("resources.arsc"))
            zip.write(byteArrayOf(0x52, 0x53, 0x54))
            zip.closeEntry()
        }
    }
}
