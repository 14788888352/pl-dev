package t.mma.hooks.items.tiantianmusic

import android.content.Context
import android.media.MediaMetadataRetriever
import t.mma.media.AudioTransformBridge
import t.mma.utils.HLog
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlin.math.*

/** Local inputs only. All expensive operations run on the editor's bounded worker. */
internal object TiantianMusicAudioProcessor {
    private const val MAX_INPUT_BYTES = 64L * 1024 * 1024
    private const val MAX_DURATION_MS = 3_600_000L
    private const val HZ = 24_000
    private const val MAX_RATE = 192_000
    private const val MAX_CLIP_MS = 60_000L
    data class Track(val file: File, val title: String, val durationMs: Long, val format: String)
    data class Clip(val startMs: Long, val endMs: Long)

    fun clip(track: Track, startMs: Long, endMs: Long): Clip {
        val duration = track.durationMs.coerceIn(1, MAX_DURATION_MS)
        val start = startMs.coerceIn(0, duration - 1)
        return Clip(start, (if (endMs <= 0) duration else endMs).coerceIn(start + 1, min(duration, start + MAX_CLIP_MS)))
    }

    fun importAudio(context: Context, source: File, displayName: String = source.name,
                    cancelled: () -> Boolean = { false }): Track? {
        if (!source.isFile || source.length() !in 1..MAX_INPUT_BYTES || cancelled()) return null
        val retriever = MediaMetadataRetriever()
        val duration = try {
            retriever.setDataSource(source.absolutePath)
            if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") return null
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
        } catch (error: Throwable) {
            HLog.e("[Hchat:TiantianMusic] 读取音频元数据失败", error)
            return null
        } finally {
            runCatching { retriever.release() }
                .onFailure { HLog.e("[Hchat:TiantianMusic] 释放元数据读取器失败", it) }
        }
        if (duration !in 1..MAX_DURATION_MS || cancelled()) return null
        val root = File(context.cacheDir, "hchat_tiantian_music")
        check(root.isDirectory || root.mkdirs()) { "无法创建音频缓存" }
        cleanup(root)
        val extension = source.extension.lowercase(Locale.ROOT).takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "audio"
        val target = File.createTempFile("track_", ".$extension", root)
        var complete = false
        try {
            source.inputStream().use { input -> target.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    if (cancelled()) return null
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    check(total <= MAX_INPUT_BYTES) { "音频超过 64 MiB" }
                    output.write(buffer, 0, count)
                }
            } }
            if (cancelled() || target.length() == 0L) return null
            val name = displayName.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
                .filter { !it.isISOControl() }.trim().take(160).ifBlank { "本地音频" }
            complete = true
            return Track(target, name, duration, extension.uppercase(Locale.ROOT))
        } catch (error: Throwable) {
            HLog.e("[Hchat:TiantianMusic] 导入音频失败", error)
            return null
        } finally { if (!complete) target.delete() }
    }

    fun createVoice(track: Track, startMs: Long, endMs: Long, dynamic: Boolean,
                    output: File, cancelled: () -> Boolean): Int = render(track, output, cancelled) { pcm, rate ->
        val bytes = processed(pcm, rate, clip(track, startMs, endMs), dynamic, cancelled)
        if (bytes.isEmpty() || cancelled()) return@render 0
        val raw = File.createTempFile("clip_", ".pcm", output.parentFile)
        try {
            raw.writeBytes(bytes)
            if (cancelled()) return@render 0
            check(AudioTransformBridge().pcmToSilk(raw.absolutePath, output.absolutePath, HZ, HZ, 1) == 0 && output.length() > 0) { "Silk 编码失败" }
            if (cancelled()) 0 else duration(bytes)
        } finally { raw.delete() }
    }

    /** WAV preview uses exactly the same crop, resampler and enhancement as voice encoding. */
    fun createPreview(track: Track, startMs: Long, endMs: Long, dynamic: Boolean,
                      output: File, cancelled: () -> Boolean): Int = render(track, output, cancelled) { pcm, rate ->
        val bytes = processed(pcm, rate, clip(track, startMs, endMs), dynamic, cancelled)
        if (bytes.isEmpty() || cancelled()) return@render 0
        output.outputStream().use { out ->
            fun le(value: Int, count: Int) { repeat(count) { out.write(value ushr (8 * it) and 255) } }
            out.write("RIFF".toByteArray()); le(36 + bytes.size, 4); out.write("WAVEfmt ".toByteArray())
            le(16, 4); le(1, 2); le(1, 2); le(HZ, 4); le(HZ * 2, 4); le(2, 2); le(16, 2)
            out.write("data".toByteArray()); le(bytes.size, 4); out.write(bytes)
        }
        if (cancelled()) 0 else duration(bytes)
    }

    /** Half-second energy/texture windows; a heuristic, not semantic chorus recognition. */
    fun suggestChorus(track: Track, cancelled: () -> Boolean): Clip? {
        val scratch = File.createTempFile("chorus_", ".tmp", track.file.parentFile)
        var result: Clip? = null
        try {
            render(track, scratch, cancelled) { pcm, rate ->
                val scores = ArrayList<Double>()
                val block = ByteArray(rate) // 0.5 seconds, PCM16 mono; bounded below 192 KiB.
                pcm.inputStream().use { input ->
                    while (!cancelled()) {
                        var count = 0
                        while (count < block.size) {
                            val n = input.read(block, count, block.size - count)
                            if (n < 0) break
                            count += n
                        }
                        val frames = count / 2
                        if (frames == 0) break
                        var power = 0.0; var texture = 0.0; var previous = 0.0
                        for (i in 0 until frames) {
                            val x = sample(block, i) / 32768.0
                            power += x * x; texture += abs(x - previous); previous = x
                        }
                        scores += sqrt(power / frames) * (1.0 + min(0.5, texture / frames))
                        if (count < block.size) break
                    }
                }
                if (cancelled() || scores.isEmpty()) return@render 0
                val window = min(60, scores.size) // up to 30 seconds; caller can adjust.
                var sum = scores.take(window).sum(); var best = sum; var bestIndex = 0
                for (i in window until scores.size) {
                    sum += scores[i] - scores[i - window]
                    if (sum > best) { best = sum; bestIndex = i - window + 1 }
                }
                result = clip(track, bestIndex * 500L, (bestIndex + window) * 500L)
                1
            }
        } finally { scratch.delete() }
        return if (cancelled()) null else result
    }

    private inline fun render(track: Track, output: File, cancelled: () -> Boolean,
                              block: (File, Int) -> Int): Int {
        output.delete()
        if (cancelled()) return 0
        check(track.file.isFile && track.durationMs in 1..MAX_DURATION_MS) { "音频不可用" }
        val root = output.parentFile ?: error("输出目录不存在")
        check(root.isDirectory || root.mkdirs()) { "无法创建输出目录" }
        val pcm = File.createTempFile("decode_", ".pcm", root)
        var success = false
        try {
            val decoded = AudioTransformBridge().autoToMonoPcmWithInfo(track.file.absolutePath, pcm.absolutePath, HZ)
            check(decoded.code == 0 && decoded.sampleRate in 8_000..MAX_RATE && pcm.length() >= 2 &&
                pcm.length() <= (MAX_DURATION_MS / 1000 + 2) * decoded.sampleRate * 2L) { "音频解码失败或内容过长" }
            if (cancelled()) return 0
            val result = block(pcm, decoded.sampleRate)
            success = result > 0 && !cancelled()
            return if (success) result else 0
        } finally { pcm.delete(); if (!success) output.delete() }
    }

    private fun processed(pcm: File, rate: Int, clip: Clip, dynamic: Boolean, cancelled: () -> Boolean): ByteArray {
        // Only the selected <=60s is retained, never the entire decoded track.
        val total = pcm.length() / 2
        val first = (clip.startMs * rate / 1000).coerceAtMost(total)
        val last = (clip.endMs * rate / 1000).coerceAtMost(total)
        if (last <= first || cancelled()) return ByteArray(0)
        val frames = ((last - first) * HZ / rate).toInt().coerceAtLeast(1)
        val result = ByteArray(frames * 2)
        RandomAccessFile(pcm, "r").use { input ->
            val buffer = ByteArray(16 * 1024)
            var loadedStart = -1L; var loaded = 0
            fun read(index: Long): Int {
                val byte = index * 2
                if (byte < loadedStart || byte + 1 >= loadedStart + loaded) {
                    loadedStart = byte; input.seek(byte); loaded = input.read(buffer)
                }
                check(loaded >= 2) { "音频片段不完整" }
                val offset = (byte - loadedStart).toInt()
                return ((buffer[offset].toInt() and 255) or (buffer[offset + 1].toInt() shl 8)).toShort().toInt()
            }
            for (i in 0 until frames) {
                if ((i and 0x3fff) == 0 && cancelled()) return ByteArray(0)
                val pos = first + i.toDouble() * rate / HZ
                val left = pos.toLong().coerceAtMost(last - 1)
                val a = read(left); val b = read(min(left + 1, last - 1))
                put(result, i, (a + (b - a) * (pos - left)).roundToInt())
            }
        }
        return if (dynamic) enhance(result, cancelled) else result
    }

    private fun enhance(bytes: ByteArray, cancelled: () -> Boolean): ByteArray {
        val frames = bytes.size / 2
        var power = 0.0
        for (i in 0 until frames) {
            if ((i and 0x3fff) == 0 && cancelled()) return ByteArray(0)
            val x = sample(bytes, i) / 32768.0; power += x * x
        }
        val rms = sqrt(power / max(1, frames)); val gain = min(2.6, if (rms > 0.001) 0.16 / rms else 1.0)
        var low = 0.0; var previous = 0.0
        for (i in 0 until frames) {
            if ((i and 0x3fff) == 0 && cancelled()) return ByteArray(0)
            val x = sample(bytes, i) / 32768.0
            low += 0.02 * (x - low)
            val y = (x + low * 0.55 + (x - previous) * 0.35) * gain; previous = x
            val a = abs(y); val compressed = if (a > 0.35) 0.35 + (a - 0.35) * 0.30 else a
            put(bytes, i, (sign(y) * tanh(compressed * 1.25) / tanh(1.25) * 1.1 * 32767).roundToInt())
        }
        return bytes
    }

    private fun sample(bytes: ByteArray, i: Int): Int = ((bytes[i * 2].toInt() and 255) or (bytes[i * 2 + 1].toInt() shl 8)).toShort().toInt()
    private fun put(bytes: ByteArray, i: Int, value: Int) { val v = value.coerceIn(-32768, 32767); bytes[i * 2] = v.toByte(); bytes[i * 2 + 1] = (v shr 8).toByte() }
    private fun duration(bytes: ByteArray): Int = (bytes.size / 2L * 1000 / HZ).toInt().coerceAtLeast(1)
    private fun cleanup(root: File) { val cutoff = System.currentTimeMillis() - 86_400_000; root.listFiles()?.forEach { if (it.isFile && it.lastModified() < cutoff) it.delete() } }
}
