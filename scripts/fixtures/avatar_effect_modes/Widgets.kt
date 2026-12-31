package android.widget

import android.graphics.Paint
import android.view.View

class ImageView : View()
class TextLayout(
    private val lefts: FloatArray = floatArrayOf(0f),
    private val rights: FloatArray = floatArrayOf(40f),
    private val baselines: IntArray = intArrayOf(12)
) {
    val lineCount get() = lefts.size
    fun getLineLeft(line: Int): Float = lefts[line]
    fun getLineRight(line: Int): Float = rights[line]
    fun getLineBaseline(line: Int): Int = baselines[line]
}
class TextView : View() {
    var layout: TextLayout? = TextLayout()
    val paint = Paint(0)
    var baseline = 14
    var totalPaddingLeft = 2
    var scrollX = 0
}
