package com.callagent.gateway.fleet

import com.callagent.gateway.sip.SipTrust
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The device's side of the panel connection.
 *
 * Plain HTTPS: the same client the update check uses, with the panel's
 * certificate trusted the way SIP's is — through [SipTrust], so an imported
 * private CA works for both.
 */
class FleetClient(
    private val baseUrl: String,
    private val deviceId: String,
    private val deviceSecret: String,
    private val trust: SipTrust? = null
) {

    /** How long a call may take before it is given up on. */
    private val timeoutMs = 15_000

    @Throws(Exception::class)
    fun pair(
        code: String,
        name: String,
        model: String,
        os: String,
        appVersion: String
    ): String {
        // The device id is not sent: the panel owns the line identity and
        // answers with it.  Every value goes through JSONObject.quote — the
        // name is typed by a human and may contain a quote or a newline.
        val body = """{"code":${JSONObject.quote(code)},""" +
            """"device_secret":${JSONObject.quote(deviceSecret)},""" +
            """"name":${JSONObject.quote(name)},"model":${JSONObject.quote(model)},""" +
            """"os":${JSONObject.quote(os)},"app_version":${JSONObject.quote(appVersion)}}"""
        val response = post("/agent/pair", body, authenticate = false)
        val id = extract(response, "device_id")
        if (id.isEmpty()) throw IllegalStateException("the panel did not assign a device")
        return id
    }

    fun hello(name: String, model: String, os: String, appVersion: String): Boolean =
        post(
            "/agent/hello",
            """{"device_id":${JSONObject.quote(deviceId)},"name":${JSONObject.quote(name)},""" +
                """"model":${JSONObject.quote(model)},"os":${JSONObject.quote(os)},""" +
                """"app_version":${JSONObject.quote(appVersion)}}"""
        ).isNotEmpty()

    fun postStatus(json: String): Boolean = post("/agent/status", json).isNotEmpty()

    fun postResult(json: String): Boolean = post("/agent/result", json).isNotEmpty()

    /** The next command, or null when the panel had none. */
    fun pollCommand(timeoutMs: Int): String? {
        val connection = open("/agent/poll?timeout=" + (timeoutMs / 1000), timeoutMs + 5000)
            ?: return null
        return try {
            val text = connection.inputStream.bufferedReader().readText().trim()
            if (text.isEmpty()) null else text
        } catch (e: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    /** The body of a long-lived stream; the caller reads it to the end. */
    fun openStream(channel: String): InputStream? {
        val connection = open("/agent/stream?channel=$channel", 0) ?: return null
        return try {
            connection.inputStream
        } catch (e: Exception) {
            connection.disconnect()
            null
        }
    }

    fun close() {}

    private fun post(path: String, body: String, authenticate: Boolean = true): String {
        val connection = open(path, timeoutMs) ?: return ""
        return try {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val text = connection.inputStream.bufferedReader().readText()
            if (connection.responseCode in 200..299) text else ""
        } catch (e: Exception) {
            ""
        } finally {
            connection.disconnect()
        }
    }

    private fun open(path: String, readTimeoutMs: Int): HttpURLConnection? = try {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        if (connection is HttpsURLConnection && trust != null) {
            connection.sslSocketFactory = trust.socketFactory()
        }
        connection.requestMethod = if (path.contains("stream") || path.contains("poll")) "GET" else "POST"
        connection.connectTimeout = timeoutMs
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("Authorization", "Bearer $deviceSecret")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("User-Agent", "devicetools")
        // Not connected here on purpose: setDoOutput() throws once the
        // connection is open, and post() sets it after open() returns.
        connection
    } catch (e: Exception) {
        null
    }

    private fun extract(json: String, key: String): String = try {
        org.json.JSONObject(json).optString(key)
    } catch (e: Exception) {
        ""
    }
}
