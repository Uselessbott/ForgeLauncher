package dev.forge.launcher.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * The JNI bridge to the Rust engine.
 *
 * The entire engine is reached through [call]: a namespaced action plus a JSON
 * payload. Responses are always `{"ok":true,"data":…}` or
 * `{"ok":false,"error":…}`, so this class stays tiny while the engine grows.
 */
object ForgeCore {

    @Volatile
    private var loaded = false

    @Synchronized
    private fun ensureLoaded() {
        if (!loaded) {
            System.loadLibrary("forge_core")
            loaded = true
        }
    }

    private external fun nativeInit(dbPath: String): String
    private external fun nativeDispatch(action: String, payload: String): String
    private external fun nativeReady(): String

    /** Opens the database. Safe to call more than once. */
    fun init(dbPath: String): JSONObject {
        ensureLoaded()
        return JSONObject(nativeInit(dbPath))
    }

    fun isReady(): Boolean {
        ensureLoaded()
        return JSONObject(nativeReady()).optBoolean("ready", false)
    }

    /** Raw envelope, never throws. */
    fun call(action: String, payload: JSONObject = JSONObject()): JSONObject {
        ensureLoaded()
        val raw = nativeDispatch(action, payload.toString())
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
                .put("ok", false)
                .put("error", "malformed engine response")
        }
    }

    fun ok(response: JSONObject): Boolean = response.optBoolean("ok", false)

    fun error(response: JSONObject): String =
        response.optString("error", "unknown engine error")

    fun dataObject(response: JSONObject): JSONObject =
        response.optJSONObject("data") ?: JSONObject()

    fun dataArray(response: JSONObject): JSONArray =
        response.optJSONArray("data") ?: JSONArray()

    /** Convenience for calls that must succeed. */
    fun requireData(action: String, payload: JSONObject = JSONObject()): JSONObject {
        val response = call(action, payload)
        if (!ok(response)) error(error(response))
        return dataObject(response)
    }
}
