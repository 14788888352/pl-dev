package t.mma.hooks.items.homesidepanel.panel.data

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.util.concurrent.TimeUnit

/** Explicit HTTPS allowlist, no redirects, bounded decoded body and an overall call deadline. */
internal class PanelDataHttp(private val createClient: () -> OkHttpClient = {
    OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()
}) {
    private val lock = Any()
    private var closed = false
    private val clientHolder = lazy(createClient)
    private val client get() = clientHolder.value

    fun get(url: String, scope: PanelDataRequests.Scope, limit: Int = MAX_JSON_BYTES): String {
        require(isAllowed(url)) { "Unexpected panel data endpoint" }
        scope.ensureActive()
        val call = synchronized(lock) {
            check(!closed) { "Panel data transport is closed" }
            client.newCall(Request.Builder().url(url).get()
                .header("Accept", "application/json").header("User-Agent", "Hchat-PanelData/1.0").build())
        }
        val unregister = scope.onCancel { call.cancel() }
        try {
            return call.execute().use { response ->
                scope.ensureActive()
                check(response.isSuccessful) { "Panel data HTTP ${response.code}" }
                val body = checkNotNull(response.body) { "Empty panel response" }
                check(body.contentLength() <= limit) { "Panel response exceeds body limit" }
                body.byteStream().use { readBounded(it, limit, scope).toString(Charsets.UTF_8) }
            }
        } finally { unregister() }
    }

    fun close() {
        val initialized = synchronized(lock) {
            closed = true
            if (clientHolder.isInitialized()) client else null
        }
        if (initialized != null) {
            initialized.dispatcher.cancelAll()
            initialized.connectionPool.evictAll()
            initialized.dispatcher.executorService.shutdown()
        }
    }

    companion object {
        const val MAX_JSON_BYTES = 256 * 1024
        const val MAX_HITOKOTO_BYTES = 32 * 1024
        private val HOSTS = setOf("api.open-meteo.com", "geocoding-api.open-meteo.com", "v1.hitokoto.cn")
        fun isAllowed(url: String): Boolean = runCatching {
            val parsed = URI(url)
            parsed.scheme == "https" && parsed.host in HOSTS && parsed.userInfo == null &&
                parsed.port in setOf(-1, 443) && parsed.fragment == null
        }.getOrDefault(false)

        fun readBounded(input: InputStream, limit: Int, scope: PanelDataRequests.Scope): ByteArray {
            require(limit in 1..MAX_JSON_BYTES)
            val output = ByteArrayOutputStream(minOf(limit, 4096))
            val buffer = ByteArray(4096)
            while (true) {
                scope.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                check(output.size() + count <= limit) { "Panel response exceeds body limit" }
                output.write(buffer, 0, count)
            }
            scope.ensureActive()
            return output.toByteArray()
        }
    }
}
