package com.callagent.gateway.fleet

import org.json.JSONObject

/** A command the panel asked the device to carry out. */
sealed class FleetCommand {
    data class SendSms(val to: String, val text: String) : FleetCommand()
    data class Ussd(val code: String) : FleetCommand()
    data class Journal(val limit: Int) : FleetCommand()
    data class SmsHistory(val limit: Int) : FleetCommand()
    data class CaptureFrame(val width: Int) : FleetCommand()
    data class Tap(val x: Int, val y: Int) : FleetCommand()
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val durationMs: Int) : FleetCommand()
    data class Key(val code: Int) : FleetCommand()
    data class Text(val text: String) : FleetCommand()
    data object ListenStart : FleetCommand()
    data object ListenStop : FleetCommand()
}

/** The result of reading a command: either a command or a reason. */
sealed class Parsed {
    data class Ok(val command: FleetCommand) : Parsed()
    data class Err(val reason: String) : Parsed()
}

/**
 * Turns the panel's command into something the device can carry out.
 *
 * Shapes and types are checked here, before the command reaches anything that
 * touches the radio: a field that is not a string, or a tap that names a
 * negative coordinate, gets an error, not a stray event.  Bounds against the
 * real screen stay with the executor — the parser does not know the size.
 */
object CommandRouter {

    /** How many entries the panel may ask for at once. */
    const val MAX_LIMIT = 500

    fun parse(name: String, argsJson: String): Parsed {
        val args = try {
            JSONObject(argsJson.ifBlank { "{}" })
        } catch (e: Exception) {
            return Parsed.Err("arguments are not JSON: ${e.message}")
        }
        return when (name) {
            "send_sms" -> {
                val to = text(args, "to").trim()
                val body = text(args, "text")
                if (to.isEmpty()) Parsed.Err("no recipient") else Parsed.Ok(FleetCommand.SendSms(to, body))
            }
            "ussd" -> {
                val code = text(args, "code").trim()
                if (code.isEmpty()) Parsed.Err("no code") else Parsed.Ok(FleetCommand.Ussd(code))
            }
            "journal" -> Parsed.Ok(FleetCommand.Journal(limit(args)))
            "sms_history" -> Parsed.Ok(FleetCommand.SmsHistory(limit(args)))
            "capture_frame" -> {
                val width = args.optInt("width", 480)
                if (width !in 240..1080) Parsed.Err("width out of range")
                else Parsed.Ok(FleetCommand.CaptureFrame(width))
            }
            "tap" -> {
                val x = args.optInt("x", -1)
                val y = args.optInt("y", -1)
                if (x < 0 || y < 0) Parsed.Err("tap outside the screen")
                else Parsed.Ok(FleetCommand.Tap(x, y))
            }
            "swipe" -> {
                val x1 = args.optInt("x1", -1); val y1 = args.optInt("y1", -1)
                val x2 = args.optInt("x2", -1); val y2 = args.optInt("y2", -1)
                if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) Parsed.Err("swipe outside the screen")
                else Parsed.Ok(FleetCommand.Swipe(x1, y1, x2, y2, args.optInt("duration_ms", 300)))
            }
            "key" -> {
                val code = args.optInt("code", -1)
                if (code < 0) Parsed.Err("no key code") else Parsed.Ok(FleetCommand.Key(code))
            }
            "text" -> {
                val body = text(args, "text")
                if (body.isEmpty()) Parsed.Err("no text") else Parsed.Ok(FleetCommand.Text(body))
            }
            "listen_start" -> Parsed.Ok(FleetCommand.ListenStart)
            "listen_stop" -> Parsed.Ok(FleetCommand.ListenStop)
            else -> Parsed.Err("unknown command '$name'")
        }
    }

    /**
     * A string field, or "" when it is absent, null or not a string.
     *
     * The value itself is read instead of asking org.json for a string:
     * Android's JSONObject turns an explicit null into the text "null", so
     * optString alone would let a panel dial the USSD code "null".
     */
    private fun text(args: JSONObject, key: String): String {
        val value = args.opt(key)
        return if (value is String) value else ""
    }

    private fun limit(args: JSONObject): Int =
        args.optInt("limit", 100).coerceIn(1, MAX_LIMIT)
}
