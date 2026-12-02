package dev.forge.launcher.platform

import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import dev.forge.launcher.ForgeApp
import dev.forge.launcher.core.ForgeCore
import dev.forge.launcher.core.ForgeRepo
import dev.forge.launcher.core.TimeCtx
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Foreground usage monitor, limit enforcer and floating timer host.
 *
 * The service wakes a few times a minute. Each wake it reconstructs foreground
 * sessions from `UsageStatsManager`, hands the elapsed seconds to the Rust
 * engine, posts any warning/limit notifications the engine reports, and
 * refreshes the floating pill. It is deliberately the *only* periodic work in
 * the launcher: no polling loops, no wakelocks beyond the alarm-driven
 * reminders.
 */
class MonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var usageStats: UsageStatsManager
    private lateinit var windowManager: WindowManager

    private var lastPollAt = 0L
    private var screenOn = true
    private var lastActivePackage: String? = null
    private var firstPoll = true

    /**
     * Where the last accounting pass stopped, persisted so a killed/restarted
     * service can pick the day's usage up again instead of silently losing it.
     */
    private val statePrefs by lazy {
        getSharedPreferences("forge_monitor_state", Context.MODE_PRIVATE)
    }

    /**
     * The package that was in front when the previous window ended. Carrying it
     * into the next window is what keeps a long foreground session accounted:
     * an application used for hours emits no new usage events, so without this
     * the window cannot tell that anything was used at all.
     */
    private var lastPolledActive: String? = null

    /** Wall-clock time of the last completed accounting pass. */
    private var lastAccountedAt = 0L

    private var pollCount = 0

    /** Set when the screen turns off, so the next tick ends every session once. */
    @Volatile
    private var sessionResetPending = false

    private var overlayPill: OverlayPill? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayAttached = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    screenOn = true
                    lastPollAt = System.currentTimeMillis()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    lastPollAt = System.currentTimeMillis()
                    lastActivePackage = null
                    lastPolledActive = null
                    // Ask the engine to end every continuous session on the
                    // next tick, once — not once per wake while the screen is
                    // off.
                    sessionResetPending = true
                    hideOverlay()
                }
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            try {
                pollOnce()
            } catch (t: Throwable) {
                // The service must never die from a transient platform error.
            }
            handler.postDelayed(this, INTERVAL_MS)
        }
    }

    /**
     * A fast, read-only probe that only decides whether the floating pill is on
     * screen. Usage accounting still happens once a minute; this just makes the
     * pill appear and disappear within seconds of opening or leaving an app
     * instead of at the next minute boundary.
     */
    private val overlayTicker = object : Runnable {
        override fun run() {
            try {
                updateOverlay(currentForegroundPackage())
            } catch (t: Throwable) {
                // Never let the pill take the service down.
            }
            handler.postDelayed(this, OVERLAY_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        usageStats = getSystemService(UsageStatsManager::class.java)
        windowManager = getSystemService(WindowManager::class.java)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, filter)
        // Resume from the last recorded pass when the service was alive a moment
        // ago (an OEM task killer, a restart), so the day's screen time keeps
        // accumulating instead of restarting from zero.
        lastPollAt = resumeStart()
        lastAccountedAt = System.currentTimeMillis()
        screenOn = true
        placedOverlayX = statePrefs.getInt(KEY_PLACED_X, UNSET)
        placedOverlayY = statePrefs.getInt(KEY_PLACED_Y, UNSET)
    }

    /**
     * The wall-clock time the next accounting window should start at.
     *
     * The previous pass time is persisted across service restarts. It is only
     * trusted when the device actually stayed awake for the whole gap (checked
     * against `elapsedRealtime`), so time spend powered off is never counted as
     * app usage, and long gaps are capped.
     */
    private fun resumeStart(): Long {
        val now = System.currentTimeMillis()
        val saved = statePrefs.getLong(KEY_LAST_ACCOUNTED_WALL, 0L)
        if (saved <= 0L || saved >= now) return now
        val wallGap = now - saved
        if (wallGap > MAX_RESUME_GAP_MS) return now
        val elapsedNow = SystemClock.elapsedRealtime()
        val elapsedSaved = statePrefs.getLong(KEY_LAST_ACCOUNTED_ELAPSED, 0L)
        val stayedAwake = elapsedSaved > 0L &&
            elapsedNow > elapsedSaved &&
            abs(wallGap - (elapsedNow - elapsedSaved)) <= 90_000L
        return if (stayedAwake) saved else now
    }

    private fun persistCursor() {
        statePrefs.edit()
            .putLong(KEY_LAST_ACCOUNTED_WALL, lastAccountedAt)
            .putLong(KEY_LAST_ACCOUNTED_ELAPSED, SystemClock.elapsedRealtime())
            .apply()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!ForgeApp.ensureEngine(applicationContext)) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(Notifications.TRACKING_ID, Notifications.tracking(this, "Monitoring app time"))
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(overlayTicker)
        handler.post(ticker)
        handler.post(overlayTicker)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(overlayTicker)
        try {
            unregisterReceiver(screenReceiver)
        } catch (t: Throwable) {
            // Already unregistered.
        }
        hideOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // -----------------------------------------------------------------------
    // The accounting pass
    // -----------------------------------------------------------------------

    private fun pollOnce() {
        val now = System.currentTimeMillis()
        val begin = lastPollAt
        lastPollAt = now

        // Seed from the app that was in front when the last window closed; only
        // the very first pass of a session has to look the current app up, and it
        // looks further back so a long session interrupted by a restart is still
        // attributed correctly.
        val lookback = if (firstPoll) RESUME_LOOKBACK_MS else LOOKBACK_MS
        val carried = lastPolledActive ?: scanForeground(begin - lookback, begin).first
        firstPoll = false
        val scan = if (screenOn) scanUsage(begin, now, carried) else ScanResult(emptyList(), null)
        lastPolledActive = scan.active
        lastActivePackage = scan.active
        lastAccountedAt = now
        persistCursor()

        // The engine always receives the current foreground package (empty when
        // nothing is active) so continuous-usage sessions begin and end
        // accurately even when a window produced no samples. While the screen is
        // off we record once, to end sessions, then stay quiet.
        var changed = false
        var expired = false
        if (screenOn || sessionResetPending) {
            sessionResetPending = false
            val samples = JSONArray()
            scan.samples.forEach { sample ->
                samples.put(
                    JSONObject()
                        .put("package", sample.packageName)
                        .put("seconds", sample.seconds),
                )
            }
            val response = ForgeCore.call(
                "usage.record",
                TimeCtx.payload("samples" to samples, "active" to (scan.active ?: "")),
            )
            if (ForgeCore.ok(response)) {
                val data = ForgeCore.dataObject(response)
                val warned = data.optJSONArray("newly_warned")
                val newlyRestricted = data.optJSONArray("newly_restricted")
                handleWarnings(warned, data.optJSONArray("timers"))
                handleRestrictions(newlyRestricted)
                if (scan.active != null && newlyRestricted?.containsPackage(scan.active) == true) {
                    // The allowance ran out while the app is in front.
                    expired = true
                }
                handleUsageReminders(data.optJSONArray("reminders"))
                changed = (warned?.length() ?: 0) > 0 || (newlyRestricted?.length() ?: 0) > 0
            }
        }

        // A restricted application must not be usable: whenever it reaches the
        // front (e.g. reopened from Recents) the launcher takes the user home
        // again. Android does not let a launcher force-stop another app, so this
        // plus hiding it everywhere is the strongest enforcement available.
        if (!expired && scan.active != null && ForgeRepo.snapshot.isRestricted(scan.active)) {
            expired = true
        }
        if (expired) returnHomeForExpiredApp(scan.active)

        // Lift restrictions whose reset time has passed even if the app was
        // never opened again.
        val tick = ForgeCore.call("usage.tick", TimeCtx.payload())
        val restored = if (ForgeCore.ok(tick)) {
            ForgeCore.dataObject(tick).optJSONArray("restored")?.length() ?: 0
        } else {
            0
        }

        // Republish the UI state on every change and otherwise once a minute;
        // a full bootstrap is too heavy for every accounting pass.
        pollCount += 1
        if (changed || restored > 0 || pollCount % 3 == 0) ForgeRepo.refreshAsync()
    }

    /**
     * The package currently in the foreground, read from just the last minute of
     * usage events. When the window holds no events at all the app that was in
     * front has simply stayed in front, so the last known package is kept.
     */
    private fun currentForegroundPackage(): String? {
        if (!screenOn) return null
        val now = System.currentTimeMillis()
        val (packageName, sawEvent) = scanForeground(now - OVERLAY_PROBE_MS, now)
        if (sawEvent) lastActivePackage = packageName
        return lastActivePackage
    }

    /**
     * The last package in front at [to], plus whether any event was seen in
     * `[from, to]`.
     */
    private fun scanForeground(from: Long, to: Long): Pair<String?, Boolean> {
        val events = try {
            usageStats.queryEvents(from, to)
        } catch (t: Throwable) {
            return null to false
        }
        val event = UsageEvents.Event()
        var current: String? = null
        var sawEvent = false
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val packageName = event.packageName ?: continue
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                    current = packageName
                    sawEvent = true
                }
                UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                    if (current == packageName) current = null
                    sawEvent = true
                }
            }
        }
        return current to sawEvent
    }

    private data class Sample(val packageName: String, val seconds: Long)
    private data class ScanResult(val samples: List<Sample>, val active: String?)

    /**
     * Reconstructs foreground sessions in `[begin, end]`.
     *
     * [carried] is the application that was in front when the previous window
     * ended, so a long session keeps being counted: an application that stays in
     * the foreground emits no further events, and a window that only waits for
     * events would record nothing for it.
     */
    private fun scanUsage(begin: Long, end: Long, carried: String?): ScanResult {
        val events = try {
            usageStats.queryEvents(begin, end)
        } catch (t: Throwable) {
            null
        }

        val totals = HashMap<String, Long>()
        var activePackage = carried
        var activeSince = begin

        fun attribute(packageName: String, from: Long, to: Long) {
            val start = max(from, begin)
            val stop = min(to, end)
            if (stop <= start) return
            totals[packageName] = (totals[packageName] ?: 0L) + (stop - start)
        }

        if (events != null) {
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val packageName = event.packageName ?: continue
                val timestamp = event.timeStamp
                when (event.eventType) {
                    UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                        if (activePackage != null && activeSince < timestamp) {
                            attribute(activePackage, activeSince, timestamp)
                        }
                        activePackage = packageName
                        activeSince = timestamp
                    }
                    UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                        if (activePackage == packageName) {
                            attribute(packageName, activeSince, timestamp)
                            activePackage = null
                            activeSince = timestamp
                        }
                    }
                }
            }
        }
        if (activePackage != null) attribute(activePackage, activeSince, end)

        val samples = totals.entries
            .map { Sample(it.key, it.value / 1000L) }
            .filter { it.seconds > 0L }
        return ScanResult(samples, activePackage)
    }

    private fun handleWarnings(packages: JSONArray?, timers: JSONArray?) {
        if (packages == null || packages.length() == 0) return
        Notifications.ensureChannels(this)
        for (i in 0 until packages.length()) {
            val pkg = packages.optString(i)
            if (pkg.isBlank()) continue
            val remaining = timers?.let { list ->
                (0 until list.length())
                    .mapNotNull { list.optJSONObject(it) }
                    .firstOrNull { it.optString("package") == pkg }
                    ?.optLong("remaining_seconds", 0L)
            } ?: 0L
            Notifications.notifyWarning(this, pkg, labelFor(pkg), remaining)
        }
    }

    private fun handleRestrictions(packages: JSONArray?) {
        if (packages == null || packages.length() == 0) return
        Notifications.ensureChannels(this)
        for (i in 0 until packages.length()) {
            val pkg = packages.optString(i)
            if (pkg.isBlank()) continue
            Notifications.notifyLimitReached(this, pkg, labelFor(pkg))
        }
    }

    /**
     * An ordinary launcher cannot force-stop another package. When its daily
     * allowance expires while it is in the foreground, return to the selected
     * Home activity so the restricted app is no longer usable, and terminate its
     * process once it has been backgrounded — the closest a launcher can get to
     * closing it. The Rust engine has already marked it restricted, which also
     * removes it from this launcher's drawer and search until its configured
     * reset.
     */
    private fun returnHomeForExpiredApp(expiredPackage: String?) {
        lastActivePackage = null
        lastPolledActive = null
        try {
            startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
        } catch (t: Throwable) {
            // The limit notification still informs the user if Home cannot be
            // started from the current system state.
        }
        if (expiredPackage.isNullOrEmpty()) return
        // Give the app a moment to reach the background; killing a foreground
        // process is not permitted, a cached one is.
        handler.postDelayed({
            try {
                getSystemService(ActivityManager::class.java)
                    ?.killBackgroundProcesses(expiredPackage)
            } catch (t: Throwable) {
                // The package may already be gone.
            }
        }, 1200L)
    }

    private fun JSONArray.containsPackage(packageName: String): Boolean =
        (0 until length()).any { optString(it) == packageName }

    /**
     * Shows the silent heads-up category reminders the engine reported. Each is
     * informational only: no action buttons, auto-dismiss after a few seconds,
     * swipe to dismiss.
     */
    private fun handleUsageReminders(reminders: JSONArray?) {
        if (reminders == null || reminders.length() == 0) return
        Notifications.ensureChannels(this)
        for (i in 0 until reminders.length()) {
            val reminder = reminders.optJSONObject(i) ?: continue
            val pkg = reminder.optString("package")
            if (pkg.isBlank()) continue
            Notifications.notifyUsageReminder(
                this,
                pkg,
                reminder.optString("title"),
                reminder.optString("message"),
            )
        }
    }

    private fun labelFor(packageName: String): String =
        ForgeRepo.meta(packageName)?.label ?: packageName

    // -----------------------------------------------------------------------
    // Floating pill
    // -----------------------------------------------------------------------

    /** The launcher itself and the system UI never get a floating pill. */
    private fun overlayTarget(active: String?): String {
        val packageName = active ?: return ""
        if (packageName == this.packageName || packageName == SYSTEM_UI) return ""
        return packageName
    }

    /**
     * Seconds observed since the last accounting pass. The engine adds them to
     * the stored counter, so the pill advances between recordings instead of
     * stepping once per recording.
     */
    private fun pendingSeconds(target: String): Long {
        if (target.isEmpty() || !screenOn) return 0L
        // Without usage access nothing is being recorded, so the counter must not
        // invent time.
        if (!SystemAccess.hasUsageAccess(this)) return 0L
        val seconds = (System.currentTimeMillis() - lastAccountedAt) / 1000L
        return seconds.coerceIn(0L, MAX_PENDING_SECONDS)
    }

    private fun updateOverlay(active: String?) {
        if (!SystemAccess.canDrawOverlays(this)) {
            hideOverlay()
            return
        }
        val target = overlayTarget(active)
        val response = ForgeCore.call(
            "overlay.state",
            TimeCtx.payload(
                "active" to target,
                "pending_seconds" to pendingSeconds(target),
            ),
        )
        if (!ForgeCore.ok(response)) {
            hideOverlay()
            return
        }
        val data = ForgeCore.dataObject(response)
        if (!data.optBoolean("visible", false)) {
            hideOverlay()
            return
        }
        val colors = data.optJSONObject("colors")
        val pill = ensureOverlay()
        pill.setContent(
            label = data.optString("text"),
            background = safeColor(colors?.optString("bg"), 0xFF232323.toInt()),
            text = safeColor(colors?.optString("text"), Color.WHITE),
            border = safeColor(colors?.optString("border"), 0xFF3A3A3A.toInt()),
            accent = safeColor(colors?.optString("accent"), 0xFFA6A6A6.toInt()),
            danger = safeColor(colors?.optString("danger"), 0xFFC97A7A.toInt()),
            restricted = data.optBoolean("restricted", false),
            limited = data.optString("mode") == "limit",
            alpha = data.optDouble("alpha", 0.78).toFloat(),
        )
        attachOverlay(pill)
        // Where the user last dropped it wins: the local placement is written
        // synchronously on drop, while the engine copy is saved on the engine thread
        // and would otherwise leave a tick or two in which the pill is re-placed at
        // the default corner. The engine value is the fallback for a fresh install
        // or a restarted service with no local placement.
        val engineX = data.optInt("x", -1)
        val engineY = data.optInt("y", -1)
        val placed = placedOverlayX != UNSET && placedOverlayY != UNSET
        val x = if (placed) placedOverlayX else engineX
        val y = if (placed) placedOverlayY else engineY
        Log.d(TAG_OVERLAY, "state engine=($engineX,$engineY) placed=($placedOverlayX,$placedOverlayY) use=($x,$y)")
        // Never fight the user: while the pill is being dragged, the saved
        // position is stale and re-applying it would snap it out of the finger.
        if (!pill.isDragging) {
            positionOverlay(pill, x, y)
        }
    }

    private fun ensureOverlay(): OverlayPill {
        overlayPill?.let { return it }
        val pill = OverlayPill(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        pill.currentPosition = {
            val p = overlayParams
            (p?.x ?: 0) to (p?.y ?: 0)
        }
        pill.onMove = { x, y -> moveOverlay(pill, x, y) }
        pill.onDrop = { x, y ->
            // Clamp *before* persisting. A drag towards the left or top edge used to
            // store a negative coordinate, and -1 is the engine's "never placed yet"
            // sentinel — so the next tick read it back as unset and snapped the pill
            // to the default right-hand corner instead of leaving it where the user
            // dropped it.
            val (clampedX, clampedY) = clampedOverlayPosition(pill, x, y)
            moveOverlay(pill, clampedX, clampedY)
            rememberPlacement(clampedX, clampedY)
            ForgeRepo.saveOverlayPosition(clampedX, clampedY)
        }
        overlayPill = pill
        overlayParams = params
        return pill
    }

    private fun attachOverlay(pill: OverlayPill) {
        if (overlayAttached) return
        val params = overlayParams ?: return
        try {
            windowManager.addView(pill, params)
            overlayAttached = true
        } catch (t: Throwable) {
            overlayPill = null
            overlayParams = null
        }
    }

    private fun moveOverlay(pill: OverlayPill, x: Int, y: Int) {
        val params = overlayParams ?: return
        val (clampedX, clampedY) = clampedOverlayPosition(pill, x, y)
        params.x = clampedX
        params.y = clampedY
        if (overlayAttached) {
            try {
                windowManager.updateViewLayout(pill, params)
            } catch (t: Throwable) {
                // The window went away; the next tick re-adds it.
            }
        }
    }

    /**
     * Keeps the pill fully on screen. Coordinates are never negative: `-1` is the
     * engine's "not placed yet" sentinel, so a negative value must never be saved.
     */
    private fun clampedOverlayPosition(pill: OverlayPill, x: Int, y: Int): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        val maxX = max(0, metrics.widthPixels - pill.width)
        val maxY = max(0, metrics.heightPixels - pill.height)
        return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
    }

    /** Remembers the position the user just dropped the pill at. */
    private fun rememberPlacement(x: Int, y: Int) {
        placedOverlayX = x
        placedOverlayY = y
        statePrefs.edit()
            .putInt(KEY_PLACED_X, x)
            .putInt(KEY_PLACED_Y, y)
            .apply()
    }

    private fun positionOverlay(pill: OverlayPill, savedX: Int, savedY: Int) {
        val params = overlayParams ?: return
        val metrics = resources.displayMetrics
        // Only the exact (-1, -1) pair means "never positioned". Older builds could
        // store a negative x when the pill was dragged past the left edge; those are
        // clamped instead of being mistaken for "unset" (which re-centred the pill).
        if (savedX != UNSET || savedY != UNSET) {
            params.x = savedX.coerceIn(0, max(0, metrics.widthPixels - pill.width))
            params.y = savedY.coerceIn(0, max(0, metrics.heightPixels - pill.height))
            if (overlayAttached) {
                try {
                    windowManager.updateViewLayout(pill, params)
                } catch (t: Throwable) {
                    // Ignore.
                }
            }
            return
        }
        Log.d(TAG_OVERLAY, "placing pill at the default corner (no saved position)")
        // First appearance: tuck it against the right edge, a third of the way
        // down. Width is only known after layout, so adjust afterwards.
        pill.post {
            val p = overlayParams ?: return@post
            val m = resources.displayMetrics
            p.x = max(0, m.widthPixels - pill.width - (16 * density).toInt())
            p.y = m.heightPixels / 3
            if (overlayAttached) {
                try {
                    windowManager.updateViewLayout(pill, p)
                } catch (t: Throwable) {
                    // Ignore.
                }
            }
        }
    }

    private fun hideOverlay() {
        val pill = overlayPill ?: return
        if (overlayAttached) {
            try {
                windowManager.removeView(pill)
            } catch (t: Throwable) {
                // Already gone.
            }
            overlayAttached = false
        }
    }

    private val density: Float get() = resources.displayMetrics.density

    private fun safeColor(value: String?, fallback: Int): Int {
        if (value.isNullOrBlank()) return fallback
        return try {
            Color.parseColor(value)
        } catch (t: IllegalArgumentException) {
            fallback
        }
    }

    companion object {
        private const val INTERVAL_MS = 20_000L
        private const val LOOKBACK_MS = 10 * 60_000L

        /** Seed window used once per service start, so resumed sessions count too. */
        private const val RESUME_LOOKBACK_MS = 24 * 60 * 60_000L

        /** Largest gap that is reconstructed after the service was restarted. */
        private const val MAX_RESUME_GAP_MS = 15 * 60_000L

        private const val KEY_LAST_ACCOUNTED_WALL = "last_accounted_wall"
        private const val KEY_LAST_ACCOUNTED_ELAPSED = "last_accounted_elapsed"

        /** Locally remembered pill placement, so a drop survives a lagging engine write. */
        private const val KEY_PLACED_X = "overlay_placed_x"
        private const val KEY_PLACED_Y = "overlay_placed_y"

        /** Sentinel meaning "never placed". */
        const val UNSET = -1

        private const val TAG_OVERLAY = "ForgeOverlay"

        /** The pill position the user last dropped it at; [UNSET] until moved once. */
        @Volatile
        private var placedOverlayX = UNSET

        @Volatile
        private var placedOverlayY = UNSET

        /** Forgets the placed position so the next tick puts the pill back in its corner. */
        fun forgetOverlayPlacement(context: Context) {
            placedOverlayX = UNSET
            placedOverlayY = UNSET
            context.getSharedPreferences("forge_monitor_state", Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PLACED_X)
                .remove(KEY_PLACED_Y)
                .apply()
        }

        /** How often the floating pill is re-evaluated. */
        private const val OVERLAY_INTERVAL_MS = 10_000L

        /** Usage-event window used only to find the current foreground package. */
        private const val OVERLAY_PROBE_MS = 60_000L

        /** Upper bound for the time added to the stored counter between passes. */
        private const val MAX_PENDING_SECONDS = 180L

        /** The shade and the keyguard put System UI in the foreground. */
        private const val SYSTEM_UI = "com.android.systemui"

        /**
         * Starts or stops the monitor depending on whether it has anything to
         * do: usage access granted, and either the floating timer is on (it needs
         * usage for every app), at least one enabled timer exists, or some
         * categorised application has reminders on. Called after every
         * settings/category change, on resume and on boot.
         */
        fun sync(context: Context) {
            val appContext = context.applicationContext
            if (!ForgeApp.ensureEngine(appContext)) return
            if (shouldRun(appContext)) start(appContext) else stop(appContext)
        }

        fun start(context: Context) {
            val intent = Intent(context, MonitorService::class.java)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (t: Throwable) {
                // Foreground start not permitted from this moment; the next
                // visible launch or boot will bring it up.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }

        private fun shouldRun(context: Context): Boolean {
            if (!SystemAccess.hasUsageAccess(context)) return false
            val response = ForgeCore.call("bootstrap", TimeCtx.payload())
            if (!ForgeCore.ok(response)) return false
            val data = ForgeCore.dataObject(response)
            val settings = data.optJSONObject("settings")

            // The floating timer shows every application's usage, so the monitor
            // has to record usage whenever the timer is switched on.
            if (settings == null || settings.optBoolean("overlay_enabled", true)) {
                return true
            }

            // Reaching here means the floating timer is switched off.
            // Per-application daily timers still need the monitor.
            if (settings.optBoolean("timers_enabled", true)) {
                val timers = data.optJSONArray("timers")
                if (timers != null) {
                    for (i in 0 until timers.length()) {
                        val timer = timers.optJSONObject(i) ?: continue
                        if (timer.optBoolean("enabled", true) && timer.optLong("limit_seconds", 0L) > 0L) {
                            return true
                        }
                    }
                }
            }

            // Category reminders: only when globally enabled, at least one
            // category profile is on, and some app actually carries a category
            // with reminders enabled.
            if (settings.optBoolean("usage_reminders_enabled", true)) {
                val productive = settings.optBoolean("productive_reminders_enabled", true)
                val distracting = settings.optBoolean("distracting_reminders_enabled", true)
                if (productive || distracting) {
                    val apps = data.optJSONArray("apps")
                    if (apps != null) {
                        for (i in 0 until apps.length()) {
                            val app = apps.optJSONObject(i) ?: continue
                            if (!app.optBoolean("remind_enabled", true)) continue
                            when (app.optString("usage_category", "none")) {
                                "productive" -> if (productive) return true
                                "distracting" -> if (distracting) return true
                            }
                        }
                    }
                }
            }
            return false
        }
    }
}

/**
 * The floating timer: a tiny rounded pill drawn with plain Canvas calls, so it
 * costs nothing but a few strokes per minute. It is draggable; the service owns
 * the window and persists the dropped position through the engine.
 */
private class OverlayPill(context: Context) : View(context) {

    var currentPosition: (() -> Pair<Int, Int>)? = null
    var onMove: ((Int, Int) -> Unit)? = null
    var onDrop: ((Int, Int) -> Unit)? = null

    private var label: String = ""
    private var background: Int = 0xFF232323.toInt()
    private var textColor: Int = Color.WHITE
    private var borderColor: Int = 0xFF3A3A3A.toInt()
    private var accentColor: Int = 0xFFA6A6A6.toInt()
    private var dangerColor: Int = 0xFFC97A7A.toInt()
    private var restricted: Boolean = false
    private var limited: Boolean = false

    private val density = resources.displayMetrics.density
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = 13f * density
    }
    private val bounds = RectF()
    private val padHorizontal = 14f * density
    private val padVertical = 7f * density
    private val minWidth = 56f * density
    private val minHeight = 26f * density

    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false

    /** True while the user is moving the pill, so it is not re-positioned. */
    val isDragging: Boolean get() = dragging

    init {
        alpha = 0.78f
    }

    fun setContent(
        label: String,
        background: Int,
        text: Int,
        border: Int,
        accent: Int,
        danger: Int,
        restricted: Boolean,
        limited: Boolean,
        alpha: Float,
    ) {
        this.label = label
        this.background = background
        this.textColor = text
        this.borderColor = border
        this.accentColor = accent
        this.dangerColor = danger
        this.restricted = restricted
        this.limited = limited
        this.alpha = alpha.coerceIn(0.2f, 1f)
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val textWidth = textPaint.measureText(label)
        val width = max(minWidth, textWidth + padHorizontal * 2f).toInt()
        val height = max(minHeight, textPaint.textSize + padVertical * 2f).toInt()
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        val radius = height / 2f
        backgroundPaint.color = background
        canvas.drawRoundRect(bounds, radius, radius, backgroundPaint)
        borderPaint.color = when {
            restricted -> dangerColor
            // An allowance is active: the pill is a countdown, not a stopwatch.
            limited -> accentColor
            else -> borderColor
        }
        canvas.drawRoundRect(bounds, radius, radius, borderPaint)
        textPaint.color = if (restricted) dangerColor else textColor
        val metrics = textPaint.fontMetrics
        val baseline = height / 2f - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(label, width / 2f, baseline, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val (x, y) = currentPosition?.invoke() ?: (0 to 0)
                startX = x
                startY = y
                downRawX = event.rawX
                downRawY = event.rawY
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && (abs(dx) > 6f * density || abs(dy) > 6f * density)) {
                    dragging = true
                }
                if (dragging) onMove?.invoke((startX + dx).toInt(), (startY + dy).toInt())
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    onDrop?.invoke((startX + dx).toInt(), (startY + dy).toInt())
                }
                dragging = false
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
