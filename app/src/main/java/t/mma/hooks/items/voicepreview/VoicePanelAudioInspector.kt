package t.mma.hooks.items.voicepreview

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import t.mma.media.AudioTransformBridge
import t.mma.ui.miuix.VoicePanelAudio
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Inspects the original bytes; declared message length never enters this pipeline. */
internal class VoicePanelAudioInspector {
    private val codec = AudioTransformBridge()

    fun prepare(source: File, work: File, cancelled: () -> Boolean): VoicePanelAudio? {
        if (cancelled() || !source.isFile || source.length() <= 0L) return null
        check(work.isDirectory || work.mkdirs()) { "语音临时目录创建失败" }
        val format = VoicePanelAudioHeaders.detect(source)
        var playable = source
        var pcm: File? = null
        var realDuration = 0
        var sampleRate = 0
        if (format == "SILK") {
            val decoded = File(work, "decoded.pcm")
            val result = synchronized(codec) {
                codec.silkToPcm(source.absolutePath, decoded.absolutePath, PCM_RATE)
            }
            check(result == 0 && decoded.isFile && decoded.length() > 0L) { "SILK 解码失败 ($result)" }
            if (cancelled()) return null
            realDuration = VoicePanelAudioHeaders.pcmDurationMillis(decoded.length(), PCM_RATE)
            sampleRate = PCM_RATE
            pcm = decoded
            playable = File(work, "preview.wav")
            VoicePanelAudioHeaders.writeWav(decoded, playable, PCM_RATE)
        } else {
            // MediaExtractor exposes the source container/track rather than the chat UI's display time.
            val metadata = readContainer(source)
            realDuration = metadata.first
            sampleRate = metadata.second
            if (format == "WAV") {
                VoicePanelAudioHeaders.wavInfo(source)?.let { info ->
                    if (info.first > 0) realDuration = info.first
                    if (info.second > 0) sampleRate = info.second
                }
            }
            if (realDuration <= 0) realDuration = readDuration(source)
        }
        if (cancelled()) return null
        check(realDuration > 0) { "音频真实时长读取失败" }
        return VoicePanelAudio(
            playablePath = playable.absolutePath,
            sourcePath = source.absolutePath,
            realDurationMillis = realDuration,
            format = format,
            sampleRate = sampleRate,
            sourceBytes = source.length(),
            pcmPath = pcm?.absolutePath.orEmpty(),
            pcmSampleRate = PCM_RATE
        )
    }

    private fun readContainer(source: File): Pair<Int, Int> {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(source.absolutePath)
            var duration = 0
            var rate = 0
            for (index in 0 until extractor.trackCount) {
                val track = extractor.getTrackFormat(index)
                if (!track.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) continue
                if (track.containsKey(MediaFormat.KEY_DURATION)) {
                    duration = (track.getLong(MediaFormat.KEY_DURATION) / 1000L)
                        .coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                }
                if (track.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = track.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                break
            }
            duration to rate
        } catch (_: Throwable) {
            0 to 0
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun readDuration(source: File): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(source.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { retriever.release() }
        }
    }

    private companion object { const val PCM_RATE = 24_000 }
}

/** Pure file operations, separately regression tested without Android or JNI. */
internal object VoicePanelAudioHeaders {
    fun detect(source: File): String {
        val header = ByteArray(16)
        val count = FileInputStream(source).use { it.read(header) }.coerceAtLeast(0)
        fun matches(offset: Int, text: String): Boolean {
            val bytes = text.toByteArray(Charsets.US_ASCII)
            return count >= offset + bytes.size && bytes.indices.all { header[offset + it] == bytes[it] }
        }
        return when {
            matches(0, "#!SILK_V3") || (count > 0 && header[0] == 2.toByte() && matches(1, "#!SILK_V3")) -> "SILK"
            matches(0, "#!AMR-WB\n") -> "AMR-WB"
            matches(0, "#!AMR\n") -> "AMR"
            matches(0, "RIFF") && matches(8, "WAVE") -> "WAV"
            count >= 2 && header[0].toInt() and 0xff == 0xff &&
                header[1].toInt() and 0xf6 == 0xf0 -> "AAC"
            matches(0, "ID3") || (count >= 2 && header[0].toInt() and 0xff == 0xff &&
                header[1].toInt() and 0xe0 == 0xe0 && header[1].toInt() and 0x06 != 0 &&
                header[1].toInt() and 0x18 != 0x08) -> "MP3"
            matches(0, "fLaC") -> "FLAC"
            matches(0, "OggS") -> "OGG"
            matches(4, "ftyp") -> "M4A/MP4"
            else -> "未知格式"
        }
    }

    fun pcmDurationMillis(bytes: Long, sampleRate: Int): Int {
        if (bytes <= 0L || sampleRate <= 0) return 0
        return (bytes / 2L * 1000L / sampleRate).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun wavInfo(source: File): Pair<Int, Int>? = runCatching {
        RandomAccessFile(source, "r").use { input ->
            if (input.length() < 12) return@use null
            val signature = ByteArray(12).also(input::readFully)
            if (String(signature, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(signature, 8, 4, Charsets.US_ASCII) != "WAVE") return@use null
            var sampleRate = 0
            var byteRate = 0L
            var dataBytes = 0L
            while (input.filePointer + 8L <= input.length()) {
                val name = ByteArray(4).also(input::readFully).toString(Charsets.US_ASCII)
                val size = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
                val start = input.filePointer
                if (size > input.length() - start) break
                if (name == "fmt " && size >= 16L) {
                    input.skipBytes(4)
                    sampleRate = Integer.reverseBytes(input.readInt())
                    byteRate = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
                } else if (name == "data") dataBytes += size
                input.seek((start + size + (size and 1L)).coerceAtMost(input.length()))
            }
            if (byteRate <= 0L || dataBytes <= 0L) null else {
                (dataBytes * 1000L / byteRate).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() to sampleRate
            }
        }
    }.getOrNull()

    fun writeWav(pcm: File, target: File, sampleRate: Int) {
        val size = pcm.length()
        require(size in 1L..0xfffffff0L && sampleRate > 0) { "PCM 数据超出 WAV 范围" }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt((size + 36L).toInt())
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(16); putShort(1); putShort(1)
            putInt(sampleRate); putInt(sampleRate * 2); putShort(2); putShort(16)
            put("data".toByteArray(Charsets.US_ASCII)); putInt(size.toInt())
        }.array()
        FileOutputStream(target).use { output ->
            output.write(header)
            FileInputStream(pcm).use { it.copyTo(output) }
        }
    }
}
