// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.hooks.items.globalbackground

import java.io.InputStream
import java.io.OutputStream

internal object BackgroundPolicy {
    const val DEFAULT_OPACITY = 10
    val opacityRange = 1..80
    const val DIM_OVERLAY_COLOR = 0x99000000.toInt()
    const val MAX_BYTES = 32L * 1024 * 1024
    private const val MAX_PIXELS = 32L * 1024 * 1024

    // Exact Activity names, not package or substring exclusions. This list is for the image only.
    private val excluded = setOf(
        "com.tencent.mm.plugin.sns.ui.SnsOnlineVideoActivity",
        "com.tencent.mm.plugin.recordvideo.activity.MMRecordUI",
        "com.tencent.mm.plugin.fav.ui.detail.FavoriteImgDetailUI",
        "com.tencent.mm.plugin.scanner.ui.BaseScanUI",
        "com.tencent.mm.plugin.finder.ui.FinderHomeAffinityUI",
        "com.tencent.mm.plugin.lite.ui.WxaLiteAppLiteUI",
        "com.tencent.mm.ui.chatting.gallery.ImageGalleryUI",
        "com.tencent.mm.ui.chatting.gallery.ImageGalleryGridUI",
        "com.tencent.mm.ui.chatting.gallery.MediaHistoryGalleryUI",
        "com.tencent.mm.plugin.subapp.ui.gallery.GestureGalleryUI",
        "com.tencent.mm.plugin.gallery.picker.view.ImageCropUI",
        "com.tencent.mm.plugin.sns.ui.SnsBrowseUI",
        "com.tencent.mm.plugin.finder.ui.FinderShareFeedRelUI",
        "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI",
        "com.tencent.mm.plugin.gallery.ui.AlbumPreviewUI",
        "com.tencent.mm.plugin.luckymoney.ui.LuckyMoneyBeforeDetailUI",
        "com.tencent.mm.plugin.location_soso.SoSoProxyUI",
        "com.tencent.mm.plugin.finder.feed.ui.FinderProfileTimeLineUI",
        "com.tencent.mm.plugin.sns.ui.SnsGalleryUI",
        "com.tencent.mm.pluginsdk.ui.ProfileHdHeadImg",
        "com.tencent.mm.plugin.brandservice.ui.timeline.preload.ui.TmplWebViewMMUI",
        "com.tencent.mm.plugin.voip.ui.VideoActivity"
    )

    fun acceptsImage(activityName: String): Boolean = activityName !in excluded

    fun sampleSize(width: Int, height: Int): Int? {
        if (width !in 1..8192 || height !in 1..8192 || width.toLong() * height > MAX_PIXELS) return null
        var sample = 1
        while (true) {
            val w = (width + sample - 1) / sample
            val h = (height + sample - 1) / sample
            if (maxOf(w, h) <= 3072 && w.toLong() * h <= 4L * 1024 * 1024) return sample
            sample *= 2
        }
    }

    fun copyImage(input: InputStream, output: OutputStream, checkActive: () -> Unit) {
        val buffer = ByteArray(32 * 1024)
        var size = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count == -1) break
            size += count
            check(count > 0 && size <= MAX_BYTES) { "图片大小超出限制" }
            output.write(buffer, 0, count)
        }
        check(size > 0) { "图片为空" }
    }
}
