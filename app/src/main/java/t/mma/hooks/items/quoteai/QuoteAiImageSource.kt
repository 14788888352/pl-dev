package t.mma.hooks.items.quoteai

import android.graphics.BitmapFactory
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.media.WeChatImageApi
import t.mma.hooks.api.model.WeChatMessage
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Uses the existing account-aware native image API; no new host reflection. */
internal object QuoteAiImageSource {
    private const val LIMIT = 20L * 1024 * 1024

    fun prepare(message: WeChatMessage, directory: File): File {
        val api = WeChatApis.media()?.images() ?: throw IOException("图片接口尚未就绪")
        val local = LinkedHashSet<String>()
        if (message.msgId > 0) {
            WeChatApis.database()?.nativeMessageById(message.msgId)?.let { native ->
                api.resolveBestAvailablePath(native)?.takeIf { it.isNotBlank() }?.let(local::add)
            }
        }
        message.imagePath.takeIf { it.isNotBlank() }?.let { token ->
            if (File(token).isAbsolute) local += token
            api.resolvePathToken(token)?.takeIf { it.isNotBlank() }?.let(local::add)
        }
        local.map(::File).filter { it.isFile && it.canRead() && it.length() in 1..LIMIT }
            .sortedByDescending { it.length() }.firstOrNull(::validImage)?.let { file ->
                val snapshot = File(directory, "quoted-image")
                file.inputStream().use { input ->
                    snapshot.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > LIMIT) throw IOException("引用图片超过20MB")
                            output.write(buffer, 0, count)
                        }
                    }
                }
                if (validImage(snapshot)) return snapshot
            }
        val image = message.getImageMsg() ?: throw IOException("引用图片信息为空，请先打开原图")
        val original = image.bigImgUrl.isNotBlank()
        val url = if (original) image.bigImgUrl else image.midImgUrl
        val length = if (original) image.bigLength else image.midLength
        if (url.isBlank() || image.key.isBlank()) throw IOException("原图未缓存，请先打开图片后重试")
        if (length > LIMIT) throw IOException("引用图片超过20MB")
        if (!api.canDownloadCdn()) throw IOException("原图下载未就绪，请先打开图片后重试")
        val downloaded = File(directory, "quoted-download")
        val completed = CountDownLatch(1)
        val result = AtomicReference<File?>()
        val submitted = api.downloadCdn(image.md5, url, image.key, downloaded.absolutePath,
            if (original) 1 else 2, length,
            object : WeChatImageApi.DownloadCallback {
                override fun onSuccess(file: File) { result.set(file); completed.countDown() }
                override fun onError(message: String) { completed.countDown() }
            })
        if (!submitted) throw IOException("引用图片下载失败")
        if (!completed.await(45, TimeUnit.SECONDS)) throw IOException("引用图片下载超时")
        return result.get()?.takeIf(::validImage) ?: throw IOException("引用图片下载失败或内容无效")
    }

    private fun validImage(file: File): Boolean {
        if (!file.isFile || file.length() !in 1..LIMIT) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds.outWidth in 1..16384 && bounds.outHeight in 1..16384 &&
            bounds.outWidth.toLong() * bounds.outHeight <= 80_000_000L &&
            bounds.outMimeType?.startsWith("image/") == true
    }
}
