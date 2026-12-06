package io.github.onlinemo.meloxwatch.data.transfer

import android.content.res.AssetManager

/** Fixed original assets only; no private session configuration is interpolated into the page. */
internal class BrowserTransferAssets(private val assets: AssetManager) {
    class Asset(val contentType: String, val bytes: ByteArray)

    fun read(path: String): Asset {
        if (path !in BrowserTransferHttp.ASSETS) throw TransferException(TransferIssue.NOT_FOUND)
        val name = if (path == "/") "index.html" else path.removePrefix("/")
        val type = when (name.substringAfterLast('.')) {
            "html" -> "text/html; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "js" -> "text/javascript; charset=utf-8"
            else -> throw TransferException(TransferIssue.NOT_FOUND)
        }
        return try { assets.open("browser-companion/$name", AssetManager.ACCESS_STREAMING).use { input ->
            val buffer = ByteArray(TransferLimits.FRAME_BYTES + 1)
            var count = 0
            while (count < buffer.size) {
                val read = input.read(buffer, count, buffer.size - count)
                if (read < 0) break
                if (read > 0) count += read
            }
            if (count !in 1..TransferLimits.FRAME_BYTES) throw TransferException(TransferIssue.INVALID_INPUT)
            Asset(type, buffer.copyOf(count))
        } } catch (failure: TransferException) { throw failure }
          catch (_: Exception) { throw TransferException(TransferIssue.TRANSPORT_FAILED) }
    }
}
