package t.mma.hooks.items.messagemenuaggregate

import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.PathShape

/** Resource-independent copy of hchat_message_menu_plugin; used only on 8.0.80/3220. */
internal object MessageMenuAggregateIcon {
    @Volatile private var reportedResourceFailure = false

    fun load(density: Float, resource: () -> Drawable?, logger: (String, Throwable?) -> Unit): Drawable {
        try {
            return checkNotNull(resource()) { "模块菜单图标资源为空" }
        } catch (error: Throwable) {
            synchronized(this) {
                if (!reportedResourceFailure) {
                    reportedResourceFailure = true
                    logger("version=8.0.80/3220 stage=iconResource 模块图标读取失败，改用内置拼图形状", error)
                }
            }
        }
        // Same 24x24 silhouette and fill as the XML; no host resource ID or tint.
        val path = Path().apply {
            moveTo(20.5f, 11f); lineTo(19f, 11f); lineTo(19f, 7f)
            cubicTo(19f, 5.9f, 18.1f, 5f, 17f, 5f); lineTo(13f, 5f); lineTo(13f, 3.5f)
            cubicTo(13f, 2.12f, 11.88f, 1f, 10.5f, 1f)
            cubicTo(9.12f, 1f, 8f, 2.12f, 8f, 3.5f); lineTo(8f, 5f); lineTo(4f, 5f)
            cubicTo(2.9f, 5f, 2f, 5.9f, 2f, 7f); lineTo(2f, 10f); lineTo(3.5f, 10f)
            cubicTo(4.88f, 10f, 6f, 11.12f, 6f, 12.5f)
            cubicTo(6f, 13.88f, 4.88f, 15f, 3.5f, 15f); lineTo(2f, 15f); lineTo(2f, 18f)
            cubicTo(2f, 19.1f, 2.9f, 20f, 4f, 20f); lineTo(8f, 20f); lineTo(8f, 18.5f)
            cubicTo(8f, 17.12f, 9.12f, 16f, 10.5f, 16f)
            cubicTo(11.88f, 16f, 13f, 17.12f, 13f, 18.5f); lineTo(13f, 20f); lineTo(17f, 20f)
            cubicTo(18.1f, 20f, 19f, 19.1f, 19f, 18f); lineTo(19f, 14f); lineTo(20.5f, 14f)
            cubicTo(21.88f, 14f, 23f, 12.88f, 23f, 11.5f)
            cubicTo(23f, 10.12f, 21.88f, 11f, 20.5f, 11f); close()
        }
        val pixels = (24f * density.takeIf { it.isFinite() && it > 0f }.let { it ?: 1f }).toInt().coerceAtLeast(1)
        return object : ShapeDrawable(PathShape(path, 24f, 24f)) {
            init { paint.color = 0xff175921.toInt() }
            override fun getIntrinsicWidth(): Int = pixels
            override fun getIntrinsicHeight(): Int = pixels
        }
    }
}
