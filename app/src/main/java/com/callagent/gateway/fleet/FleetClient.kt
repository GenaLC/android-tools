package com.callagent.gateway.fleet

import android.util.Log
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
 *
 * The three calls the agent makes are open, so that a test can stand a
 * panel of its own in front of the agent and watch what it does with the
 * answers.
 */
open class FleetClient(
    private val baseUrl: String,
    private var deviceId: String,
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
        // The Authorization header goes out with this request as well: the
        // panel does not check it on /agent/pair, the device is recognised by
        // the secret in the body.
        val body = """{"code":${JSONObject.quote(code)},""" +
            """"device_secret":${JSONObject.quote(deviceSecret)},""" +
            """"name":${JSONObject.quote(name)},"model":${JSONObject.quote(model)},""" +
            """"os":${JSONObject.quote(os)},"app_version":${JSONObject.quote(appVersion)}}"""
        val response = postOrThrow("/agent/pair", body)
        val id = extract(response, "device_id")
        if (id.isEmpty()) throw IllegalStateException("the panel did not assign a device")
        // The client keeps the id it was given: every later call has to
        // carry it, and the caller does not have to build a new client.
        deviceId = id
        return id
    }

    fun hello(name: String, model: String, os: String, appVersion: String): Boolean =
        post(
            "/agent/hello",
            """{"device_id":${JSONObject.quote(deviceId)},"name":${JSONObject.quote(name)},""" +
                """"model":${JSONObject.quote(model)},"os":${JSONObject.quote(os)},""" +
                """"app_version":${JSONObject.quote(appVersion)}}"""
        ).isNotEmpty()

    open fun postStatus(json: String): Boolean = post("/agent/status", json).isNotEmpty()

    open fun postResult(json: String): Boolean = post("/agent/result", json).isNotEmpty()

    /**
     * The next command, or null when the panel had none.
     *
     * Null is the answer in three cases, and they are told apart in the
     * log: the panel had nothing for the device, the panel refused the
     * device (401 — it was revoked, or the secret does not match), and the
     * connection broke.  The last two are worth a word: a phone that was
     * revoked must not ask the panel every half-minute in silence.
     */
    open fun pollCommand(timeoutMs: Int): String? {
        val connection = open("/agent/poll?timeout=" + (timeoutMs / 1000), timeoutMs + 5000)
        if (connection == null) {
            Log.w(TAG, "poll failed: the panel could not be reached")
            return null
        }
        return try {
            if (connection.responseCode == 401) {
                Log.w(TAG, "poll refused: the panel does not know this device")
                return null
            }
            val text = connection.inputStream.bufferedReader().readText().trim()
            if (text.isEmpty()) null else text
        } catch (e: Exception) {
            Log.w(TAG, "poll failed: ${e.message}")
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

    private companion object {
        const val TAG = "FleetClient"
    }

    private fun post(path: String, body: String): String {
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

    /**
     * A post whose refusal carries the panel's own reason.
     *
     * The error body is read from the error stream — on a status of 400 or
     * more the input stream throws, so the reason would be lost otherwise —
     * and the panel says why: the "detail" field it uses, or "error", or the
     * body itself when it has neither.
     */
    private fun postOrThrow(path: String, body: String): String {
        val connection = open(path, timeoutMs) ?: return ""
        return try {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode in 200..299) {
                connection.inputStream.bufferedReader().readText()
            } else {
                throw IllegalStateException(reasonOf(connection))
            }
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Exception) {
            ""
        } finally {
            connection.disconnect()
        }
    }

    /** The panel's own words: its "detail" field, its "error" field, or the body. */
    private fun reasonOf(connection: HttpURLConnection): String {
        val body = try {
            connection.errorStream?.bufferedReader()?.readText()?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
        if (body.isEmpty()) {
            return "the panel refused the request (HTTP ${connection.responseCode})"
        }
        val detail = extract(body, "detail")
        if (detail.isNotEmpty()) return detail
        val error = extract(body, "error")
        if (error.isNotEmpty()) return error
        return body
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
