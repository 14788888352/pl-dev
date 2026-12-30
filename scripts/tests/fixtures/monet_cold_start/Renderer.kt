package t.mma.hooks.items.monetengine.engine

import java.io.File

object MonetThemeRenderer {
    class Palette
    class Options(val bubbleStyle: MonetBubbleStyle, val corners: Boolean)
    class Output(val colors: List<Int> = emptyList(), val drawables: List<Int> = emptyList(), val layouts: List<Int> = emptyList())
    var renderCount = 0
    fun palette(color: (String) -> Int?) = Palette()
    fun render(bindings: MonetBindings, palette: Palette, options: Options, color: (String) -> Int?): Output {
        renderCount++
        error("Cold cache path must never render")
    }
}
object MonetRuntimePackageWriter {
    fun write(file: File, names: List<String>, colors: List<Int>, drawables: List<Int>, name: String, layouts: List<Int>) {
        error("Cold cache path must never write")
    }
}
