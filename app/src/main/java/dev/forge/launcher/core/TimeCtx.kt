package dev.forge.launcher.core

import org.json.JSONObject
import java.time.LocalDate
import java.util.TimeZone

/**
 * Supplies the engine with the device's local time context.
 *
 * Rust deliberately carries no timezone database: the Kotlin layer passes the
 * current instant, the UTC offset in minutes and the local date, which is all
 * the engine needs for day boundaries, streaks and reset schedules.
 */
object TimeCtx {

    fun today(): String = LocalDate.now().toString()

    fun payload(): JSONObject {
        val now = System.currentTimeMillis()
        val offsetMinutes = TimeZone.getDefault().getOffset(now) / 60_000
        return JSONObject()
            .put("now_ms", now)
            .put("tz", offsetMinutes)
            .put("today", today())
    }

    fun payload(vararg extra: Pair<String, Any?>): JSONObject {
        val base = payload()
        extra.forEach { (key, value) -> base.put(key, value ?: JSONObject.NULL) }
        return base
    }
}
