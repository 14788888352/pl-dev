package t.mma.ui.miuix

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import org.json.JSONObject
import t.mma.BuildConfig
import t.mma.utils.HLog
import kotlin.math.min
import kotlin.math.sqrt

internal data class BranchAuthor(val id: String, val nickname: String, val avatar: String, val bitmap: Bitmap?)

/** Packaged author assets only: never read WeChat contacts, remote URLs or chat state. */
internal object BranchAuthorCatalog {
    private const val DIRECTORY = "branch_authors/"
    private const val MAX_MEMBERS = 499
    private const val MAX_CATALOG_BYTES = 2 * 1024 * 1024
    private const val MAX_IMAGE_BYTES = 128 * 1024
    private val idPattern = Regex("[a-z0-9][a-z0-9-]{0,63}")
    private val imagePattern = Regex("[a-z0-9][a-z0-9-]{0,63}\\.webp")

    fun load(context: Context): List<BranchAuthor> = load(context, BranchAuthorCatalog::class.java.classLoader)

    // Resolve from the defining module loader first: the host PackageManager may hide t.mma.
    // Keep one source for the complete load so a host asset can never be mixed into the catalog.
    internal fun load(context: Context, moduleLoader: ClassLoader?): List<BranchAuthor> {
        val source = resolveSource(context, moduleLoader)
        val bytes = source.catalog.use { stream -> stream.readBytesBounded(MAX_CATALOG_BYTES) }
        val document = JSONObject(String(bytes, Charsets.UTF_8))
        require(document.get("schemaVersion") is Int && document.getInt("schemaVersion") == 1) { "作者清单版本异常" }
        val members = document.getJSONArray("members")
        require(members.length() in 0..MAX_MEMBERS) { "作者数量超出上限" }
        val ids = HashSet<String>()
        val avatars = HashSet<String>()
        // Bound total decoded portraits to about 16MiB; profile and wall share the same images.
        val side = min(512, sqrt(16.0 * 1024 * 1024 / (4 * members.length().coerceAtLeast(1))).toInt())
        return List(members.length()) { index ->
            if (Thread.currentThread().isInterrupted) throw InterruptedException("作者读取已结束")
            val item = members.getJSONObject(index)
            require(item.get("id") is String && item.get("nickname") is String && item.get("avatar") is String) { "作者字段类型异常" }
            val id = item.getString("id")
            val name = item.getString("nickname")
            val avatar = item.getString("avatar")
            require(idPattern.matches(id) && ids.add(id)) { "作者ID异常或重复" }
            require(imagePattern.matches(avatar) && avatars.add(avatar)) { "头像路径异常或重复" }
            require(name.isNotBlank() && name.codePointCount(0, name.length) <= 80 && name.none { it.code < 32 || it.code in 127..159 }) { "作者昵称异常" }
            val image = try {
                val data = source.open(avatar).use { it.readBytesBounded(MAX_IMAGE_BYTES) }
                decodePortrait(data, side)
            } catch (interrupted: InterruptedException) { throw interrupted }
            catch (cause: Exception) {
                HLog.e("[Hchat:分支作者] 读取作者头像失败: $id", cause)
                null
            }
            BranchAuthor(id, name, avatar, image)
        }
    }

    private class AssetSource(
        val catalog: java.io.InputStream,
        val open: (String) -> java.io.InputStream
    )

    private fun resolveSource(context: Context, moduleLoader: ClassLoader?): AssetSource {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("作者读取已结束")
        if (moduleLoader != null) {
            val catalog = try {
                moduleLoader.getResourceAsStream("assets/" + DIRECTORY + "members.json")
            } catch (interrupted: InterruptedException) { throw interrupted }
            catch (cause: Exception) {
                HLog.e("[Hchat:分支作者] 模块类加载器资产读取失败，尝试模块上下文", cause)
                null
            }
            if (catalog != null) return AssetSource(catalog) { name ->
                moduleLoader.getResourceAsStream("assets/" + DIRECTORY + name)
                    ?: throw java.io.FileNotFoundException("模块头像资源缺失: $name")
            }
        }
        if (Thread.currentThread().isInterrupted) throw InterruptedException("作者读取已结束")
        // Only a verified module context may read AssetManager; never use the host's assets.
        val module = if (context.packageName == BuildConfig.APPLICATION_ID) context else
            context.createPackageContext(BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY)
        require(module.packageName == BuildConfig.APPLICATION_ID) { "作者资源上下文异常" }
        return AssetSource(module.assets.open(DIRECTORY + "members.json")) { name ->
            module.assets.open(DIRECTORY + name)
        }
    }

    private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("作者读取已结束")
            val size = read(buffer)
            if (size < 0) break
            require(out.size() + size <= limit) { "作者资源过大" }
            out.write(buffer, 0, size)
        }
        return out.toByteArray()
    }

    private fun decodePortrait(data: ByteArray, side: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 &&
            bounds.outWidth.toLong() * bounds.outHeight <= 24_000_000) { "头像尺寸异常" }
        var sample = 1
        while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
        val source = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }))
        val edge = min(source.width, source.height)
        val src = Rect((source.width - edge) / 2, (source.height - edge) / 2,
            (source.width + edge) / 2, (source.height + edge) / 2)
        val output = Bitmap.createBitmap(min(side, edge), min(side, edge), Bitmap.Config.ARGB_8888)
        Canvas(output).drawBitmap(source, src, Rect(0, 0, output.width, output.height), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        // source is a private decode temporary; published output is never recycled while drawn.
        source.recycle()
        return output
    }
}
