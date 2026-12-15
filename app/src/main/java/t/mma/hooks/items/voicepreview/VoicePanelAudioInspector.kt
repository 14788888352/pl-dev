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
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.nio.ByteBuffer
import java.nio.ByteOrder

private fun rethrowInspectionInterruption(error: Throwable) {
    var cause: Throwable? = error
    while (cause != null) {
        when (val current = cause) {
            is CancellationException, is InterruptedIOException -> throw current
            is InterruptedException -> {
                Thread.currentThread().interrupt()
                throw CancellationException("Audio inspection interrupted").also { it.initCause(current) }
            }
        }
        cause = cause.cause
    }
}

/** Inspects the original bytes; declared message length never enters this pipeline. */
internal class VoicePanelAudioInspector {
    private val codec = AudioTransformBridge()

    fun prepare(source: File, work: File, cancelled: () -> Boolean): VoicePanelAudio? {
        if (cancelled()) return null
        val before = sourceSnapshot(source)
        if (before.bytes > MAX_INPUT_BYTES) throw IOException("语音文件解码失败或格式暂不支持")
        val probe = HchatVoiceEnvelope.probe(source)
        if (probe.status == HchatVoiceEnvelope.Status.PLAIN) return preparePlain(source, work, cancelled)
        if (!probe.isEncrypted) throw IOException("语音文件解码失败或格式暂不支持")
        if (cancelled()) return null
        var notice = ""
        val decoded = try {
            HchatVoiceEnvelope.decrypt(source, File(work, "envelope"))
        } catch (error: Throwable) {
            rethrowInspectionInterruption(error)
            t.mma.utils.HLog.e("[Hchat:VoicePanel] 真实语音解密失败", error)
            notice = if (error is HchatVoiceEnvelope.PasswordRequiredException)
                "真实语音需要密码，当前可播放伪装语音" else "真实语音解密失败，当前可播放伪装语音"
            null
        }
        if (cancelled()) return null
        // Both returned handles live inside work; VoicePanelPreparation owns their lifetime and leases.
        val coverFile = decoded?.coverFile ?: HchatVoiceEnvelope.extractCover(source, File(work, "envelope")).coverFile
        val cover = preparePlain(coverFile, File(work, "cover"), cancelled) ?: return null
        val real = decoded?.let {
            try {
                preparePlain(it.realFile, File(work, "real"), cancelled)
            } catch (error: Throwable) {
                rethrowInspectionInterruption(error)
                t.mma.utils.HLog.e("[Hchat:VoicePanel] 真实语音解码失败", error)
                notice = "真实语音解码失败，当前可播放伪装语音"
                null
            }
        }
        if (cancelled()) return null
        if (before != sourceSnapshot(source)) throw IOException("语音文件仍在写入，请稍后重试")
        return cover.copy(trackLabel = "伪装语音", alternative = real?.copy(trackLabel = "真实语音"), notice = notice)
    }

    private fun preparePlain(source: File, work: File, cancelled: () -> Boolean): VoicePanelAudio? {
        if (cancelled()) return null
        val before = sourceSnapshot(source)
        if (before.bytes > MAX_INPUT_BYTES) throw IOException("语音文件解码失败或格式暂不支持")
        try {
            if (!work.isDirectory && !work.mkdirs() && !work.isDirectory) {
                throw IOException("语音文件路径读取失败，请稍后重试")
            }
        } catch (error: SecurityException) {
            throw IOException("语音文件路径读取失败，请稍后重试", error)
        }
        val format = try {
            VoicePanelAudioHeaders.detect(source)
        } catch (error: Throwable) {
            rethrowInspectionInterruption(error)
            throw IOException("语音文件路径读取失败，请稍后重试", error)
        }
        if (!VoicePanelAudioHeaders.hasPayload(source, format)) {
            throw IOException("语音文件解码失败或格式暂不支持")
        }
        var playable = source
        var pcm: File? = null
        var realDuration = 0
        var sampleRate = 0
        if (format == "SILK") {
            val decoded = File(work, "decoded.pcm")
            if (cancelled()) return null
            var codecInput: File? = null
            val result = try {
                val input = VoicePanelAudioHeaders.silkInputForCodec(source, work, cancelled) ?: return null
                codecInput = input
                synchronized(codec) { codec.silkToPcm(input.absolutePath, decoded.absolutePath, PCM_RATE) }
            } catch (error: Throwable) {
                rethrowInspectionInterruption(error)
                throw IOException("语音文件解码失败或格式暂不支持", error)
            } finally {
                codecInput?.takeIf { it != source }?.let { runCatching { it.delete() } }
            }
            if (cancelled()) return null
            if (result != 0 || !decoded.isFile || decoded.length() <= 0L || decoded.length() % 2L != 0L) {
                throw IOException("语音文件解码失败或格式暂不支持")
            }
            if (cancelled()) return null
            realDuration = VoicePanelAudioHeaders.pcmDurationMillis(decoded.length(), PCM_RATE)
            sampleRate = PCM_RATE
            if (realDuration <= 0 || sampleRate <= 0) throw IOException("语音文件解码失败或格式暂不支持")
            if (decoded.length() > MAX_OUTPUT_BYTES - WAV_HEADER_BYTES) {
                throw IOException("语音文件解码失败或格式暂不支持")
            }
            pcm = decoded
            playable = File(work, "preview.wav")
            if (cancelled()) return null
            try {
                VoicePanelAudioHeaders.writeWav(decoded, playable, PCM_RATE)
            } catch (error: Throwable) {
                rethrowInspectionInterruption(error)
                throw IOException("语音文件仍在写入，请稍后重试", error)
            }
        } else {
            // Keep a valid compressed source for MediaPlayer; decode only when metadata has no usable duration/rate.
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
            if (realDuration <= 0 || sampleRate <= 0) {
                if (cancelled()) return null
                val decoded = File(work, "decoded.pcm")
                val result = try {
                    synchronized(codec) {
                        codec.autoToMonoPcmWithInfo(source.absolutePath, decoded.absolutePath, PCM_RATE)
                    }
                } catch (error: Throwable) {
                    rethrowInspectionInterruption(error)
                    throw IOException("语音文件解码失败或格式暂不支持", error)
                }
                if (cancelled()) return null
                if (result.code != 0 || result.sampleRate <= 0 || !decoded.isFile ||
                    decoded.length() <= 0L || decoded.length() % 2L != 0L) {
                    throw IOException("语音文件解码失败或格式暂不支持")
                }
                if (cancelled()) return null
                realDuration = VoicePanelAudioHeaders.pcmDurationMillis(decoded.length(), result.sampleRate)
                sampleRate = result.sampleRate
                if (realDuration <= 0) throw IOException("语音文件解码失败或格式暂不支持")
                if (decoded.length() > MAX_OUTPUT_BYTES - WAV_HEADER_BYTES) {
                    throw IOException("语音文件解码失败或格式暂不支持")
                }
                pcm = decoded
                playable = File(work, "preview.wav")
                try {
                    VoicePanelAudioHeaders.writeWav(decoded, playable, result.sampleRate)
                } catch (error: Throwable) {
                    rethrowInspectionInterruption(error)
                    throw IOException("语音文件仍在写入，请稍后重试", error)
                }
            }
        }
        if (cancelled()) return null
        val after = sourceSnapshot(source)
        if (before != after) throw IOException("语音文件仍在写入，请稍后重试")
        if (realDuration <= 0 || sampleRate <= 0) throw IOException("语音文件解码失败或格式暂不支持")
        if (playable.length() <= 0L || playable.length() > MAX_OUTPUT_BYTES) {
            throw IOException("语音文件解码失败或格式暂不支持")
        }
        return VoicePanelAudio(
            playablePath = playable.absolutePath,
            sourcePath = source.absolutePath,
            realDurationMillis = realDuration,
            format = format,
            sampleRate = sampleRate,
            sourceBytes = before.bytes,
            pcmPath = pcm?.absolutePath.orEmpty(),
            pcmSampleRate = pcm?.let { sampleRate } ?: PCM_RATE
        )
    }

    private data class SourceSnapshot(val bytes: Long, val modified: Long)

    private fun sourceSnapshot(source: File): SourceSnapshot {
        try {
            if (!source.isFile) throw IOException("语音文件尚未下载完成，请稍后重试")
            val bytes = source.length()
            if (bytes <= 0L) throw IOException("语音文件尚未下载完成，请稍后重试")
            return SourceSnapshot(bytes, source.lastModified())
        } catch (error: SecurityException) {
            throw IOException("语音文件路径读取失败，请稍后重试", error)
        }
    }

    private fun readContainer(source: File): Pair<Int, Int> {
        var extractor: MediaExtractor? = null
        return try {
            extractor = MediaExtractor()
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
        } catch (error: Throwable) {
            rethrowInspectionInterruption(error)
            0 to 0
        } finally {
            try {
                extractor?.release()
            } catch (error: Throwable) {
                rethrowInspectionInterruption(error)
            }
        }
    }

    private fun readDuration(source: File): Int {
        var retriever: MediaMetadataRetriever? = null
        return try {
            retriever = MediaMetadataRetriever()
            retriever.setDataSource(source.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0
        } catch (error: Throwable) {
            rethrowInspectionInterruption(error)
            0
        } finally {
            try {
                retriever?.release()
            } catch (error: Throwable) {
                rethrowInspectionInterruption(error)
            }
        }
    }

    private companion object {
        const val PCM_RATE = 24_000
        const val MAX_INPUT_BYTES = 64L * 1024L * 1024L
        const val MAX_OUTPUT_BYTES = 128L * 1024L * 1024L
        const val WAV_HEADER_BYTES = 44L
    }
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
            matches(0, "#!SILK_V3") || (count > 0 && (header[0] == 2.toByte() || header[0] == 3.toByte()) && matches(1, "#!SILK_V3")) -> "SILK"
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

    /** Keep the original voice intact; only a 0x03 envelope receives a codec-compatible copy. */
    fun silkInputForCodec(source: File, work: File, cancelled: () -> Boolean = { false }): File? {
        if (cancelled()) return null
        return FileInputStream(source).use { input ->
            if (input.read() != 3) return source
            val magic = "#!SILK_V3".toByteArray(Charsets.US_ASCII)
            val header = ByteArray(magic.size)
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count < 0) return source
                offset += count
            }
            if (!header.contentEquals(magic)) return source
            val target = File.createTempFile("silk03_codec_", ".silk", work)
            var complete = false
            try {
                FileOutputStream(target).use { output ->
                    // The established Tencent SILK decoder input uses 0x02. Preserve
                    // every byte after the envelope marker, including line endings/frames.
                    output.write(2)
                    output.write(header)
                    val buffer = ByteArray(8192)
                    var copied = 1L + header.size
                    while (true) {
                        if (cancelled()) return null
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > 64L * 1024L * 1024L) throw IOException("语音文件解码失败或格式暂不支持")
                        output.write(buffer, 0, count)
                    }
                }
                if (cancelled()) return null
                complete = true
                target
            } finally {
                if (!complete) runCatching { target.delete() }
            }
        }
    }

    fun hasPayload(source: File, format: String): Boolean = source.length() > when (format) {
        // Keep the existing raw/Tencent payload gate; the codec validates actual frame lengths.
        "SILK" -> 10L
        "AMR" -> 6L
        "AMR-WB" -> 9L
        else -> 0L
    }

    fun pcmDurationMillis(bytes: Long, sampleRate: Int): Int {
        if (bytes <= 0L || sampleRate <= 0) return 0
        return (bytes / 2L * 1000L / sampleRate).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun wavInfo(source: File): Pair<Int, Int>? {
        return try {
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
        } catch (error: Throwable) {
            rethrowInspectionInterruption(error)
            null
        }
    }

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
