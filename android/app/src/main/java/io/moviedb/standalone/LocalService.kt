package io.moviedb.standalone

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

internal class ServiceError(message: String) : Exception(message)

internal class LocalService(page: String, private val token: String) {
    private val origin = Uri.parse(page).let {
        require(it.host == "127.0.0.1" && it.scheme == "http" && it.port > 0)
        "http://127.0.0.1:${it.port}"
    }

    suspend fun request(path: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        require(path.startsWith("/") && !path.startsWith("//"))
        val connection = URL(origin + path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5000
            connection.readTimeout = 90000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cookie", "moviedb=$token")
            connection.setRequestProperty("Origin", origin)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val success = connection.responseCode in 200..299
            val input = if (success) connection.inputStream else connection.errorStream
            val response = input?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (!response.trimStart().startsWith("{")) throw ServiceError("本地服务没有返回可用数据")
            val json = JSONObject(response)
            if (!success || !json.optBoolean("ok", true)) {
                val errors = json.optJSONObject("errors")
                throw ServiceError(errors?.let { it.keys().asSequence().joinToString("，") { key -> it.text(key) } }
                    ?: json.text("message").ifBlank { json.text("error").ifBlank { "操作未完成" } })
            }
            json
        } finally {
            connection.disconnect()
        }
    }

    suspend fun requestBytes(path: String): ByteArray? = withContext(Dispatchers.IO) {
        require(path.startsWith("/") && !path.startsWith("//"))
        val connection = URL(origin + path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5000
            connection.readTimeout = 20000
            connection.setRequestProperty("Cookie", "moviedb=$token")
            connection.setRequestProperty("Origin", origin)
            if (connection.responseCode !in 200..299) null else connection.inputStream.use { it.readBytes() }
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }
}
