package dev.forge.launcher.platform

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserHandle

/** A launchable application as seen by the platform. */
data class AppMeta(
    val packageName: String,
    val label: String,
    val component: String,
    val category: String,
)

/**
 * Enumerates and launches applications.
 *
 * `LauncherApps` is used instead of querying every package: it is the API
 * designed for launchers, it is fast, and it does not require
 * `QUERY_ALL_PACKAGES`.
 */
object AppCatalog {

    fun enumerate(context: Context): List<AppMeta> {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return emptyList()
        val user: UserHandle = Process.myUserHandle()
        val activities = try {
            launcherApps.getActivityList(null, user)
        } catch (t: Throwable) {
            emptyList()
        }
        return activities
            .asSequence()
            .filter { it.applicationInfo != null && it.applicationInfo.enabled }
            .map { info ->
                val packageName = info.applicationInfo.packageName
                val label = info.label?.toString()?.takeIf { it.isNotBlank() } ?: packageName
                AppMeta(
                    packageName = packageName,
                    label = label,
                    component = info.componentName.flattenToString(),
                    category = IconCategories.guess(packageName, label),
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    fun launch(context: Context, meta: AppMeta) {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val component = ComponentName.unflattenFromString(meta.component)
        if (launcherApps != null && component != null) {
            try {
                launcherApps.startMainActivity(component, Process.myUserHandle(), null, null)
                return
            } catch (t: Throwable) {
                // Fall through to the generic launch intent.
            }
        }
        launchPackage(context, meta.packageName)
    }

    fun launchPackage(context: Context, packageName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (t: Throwable) {
            // Application is not launchable; nothing sensible to do.
        }
    }
}

/**
 * Maps an application to one of the launcher's linear icon categories.
 *
 * Matching is intentionally simple and local: a package/label keyword table,
 * with the user free to override any app from its long-press menu.
 */
object IconCategories {

    /** Every category, with the label shown in the icon picker. */
    val ALL: List<Pair<String, String>> = listOf(
        "phone" to "Phone",
        "contacts" to "Contacts",
        "message" to "Messages",
        "browser" to "Browser",
        "camera" to "Camera",
        "gallery" to "Gallery",
        "music" to "Music",
        "video" to "Video",
        "media" to "Media",
        "maps" to "Maps",
        "settings" to "Settings",
        "notes" to "Notes",
        "files" to "Files",
        "calendar" to "Calendar",
        "mail" to "Mail",
        "clock" to "Clock",
        "calculator" to "Calculator",
        "weather" to "Weather",
        "game" to "Games",
        "store" to "Store",
        "social" to "Social",
        "chat" to "Chat",
        "fitness" to "Fitness",
        "health" to "Health",
        "wallet" to "Wallet",
        "finance" to "Finance",
        "recorder" to "Recorder",
        "scanner" to "Scanner",
        "documents" to "Documents",
        "package" to "Package",
        "podcast" to "Podcast",
        "book" to "Books",
        "coffee" to "Coffee",
        "network" to "Network",
        "battery" to "Battery",
        "security" to "Security",
        "terminal" to "Terminal",
        "radio" to "Radio",
        "news" to "News",
        "travel" to "Travel",
        "transport" to "Transport",
        "briefcase" to "Work",
        "education" to "Education",
        "translate" to "Translate",
        "app" to "Generic",
    )

    private val rules: List<Pair<List<String>, String>> = listOf(
        listOf("dialer", "phone", "telecom") to "phone",
        listOf("contacts", "people") to "contacts",
        listOf("whatsapp", "telegram", "signal", "messenger", "discord", "slack", "sms", "mms", "messaging", "messages") to "chat",
        listOf("chrome", "firefox", "brave", "opera", "browser", "edge", "vivaldi", "duckduckgo", "webview") to "browser",
        listOf("camera", "gcam", "snap") to "camera",
        listOf("photos", "gallery", "photopicker", "mediastore") to "gallery",
        listOf("spotify", "music", "ytmusic", "soundcloud", "deezer", "audioplayer", "phonograph", "retro") to "music",
        listOf("youtube", "video", "vlc", "player", "netflix", "primevideo", "mxtech", "exoplayer", "twitch") to "video",
        listOf("maps", "geo", "navigation", "waze", "here", "osmand") to "maps",
        listOf("settings", "preferences") to "settings",
        listOf("keep", "notes", "notion", "obsidian", "onenote", "joplin", "logseq", "colornote") to "notes",
        listOf("files", "myfiles", "documentsui", "filemanager", "explorer") to "files",
        listOf("calendar", "etar", "businesscalendar") to "calendar",
        listOf("gmail", "mail", "outlook", "proton", "thunderbird", "spark", "k9") to "mail",
        listOf("clock", "deskclock", "alarm") to "clock",
        listOf("calculator", "calc") to "calculator",
        listOf("weather", "forecast", "accuweather", "windy") to "weather",
        listOf("game", "minecraft", "pubg", "clash", "chess", "sudoku", "emulator", "retroarch") to "game",
        listOf("vending", "market", "store", "appstore", "apkpure", "f-droid", "fdroid", "aurora") to "store",
        listOf("instagram", "facebook", "twitter", "tiktok", "snapchat", "reddit", "linkedin", "pinterest", "threads", "mastodon", "tumblr") to "social",
        listOf("fitness", "workout", "gym", "strava", "steps", "yoga", "run") to "fitness",
        listOf("health", "heart", "sleep", "meditation", "calm", "headspace") to "health",
        listOf("wallet", "pay", "phonepe", "gpay", "paytm", "venmo", "cashapp") to "wallet",
        listOf("bank", "finance", "stock", "invest", "trading", "money") to "finance",
        listOf("recorder", "voice", "dolby") to "recorder",
        listOf("scanner", "scan", "qr", "lens") to "scanner",
        listOf("docs", "drive", "word", "excel", "pdf", "sheets", "slides", "office") to "documents",
        listOf("package", "installer", "manager") to "package",
        listOf("podcast", "headphones", "audiobook", "audible", "pocketcasts") to "podcast",
        listOf("book", "kindle", "reader", "librera", "moon") to "book",
        listOf("coffee", "cafe", "starbucks") to "coffee",
        listOf("wifi", "network", "speedtest", "router", "dns", "vpn") to "network",
        listOf("battery", "charge", "accu") to "battery",
        listOf("security", "antivirus", "password", "bitwarden", "keepass", "auth", "authenticator") to "security",
        listOf("terminal", "shell", "termux", "ssh", "adb") to "terminal",
        listOf("radio", "fm", "tunein") to "radio",
        listOf("news", "feed", "times", "papers", "flipboard") to "news",
        listOf("flight", "airline", "plane", "booking", "hotel", "trip") to "travel",
        listOf("train", "metro", "transit", "bus", "cab", "taxi", "uber", "ola", "lyft") to "transport",
        listOf("office", "workspace", "work", "team", "jira", "asana", "trello", "todoist") to "briefcase",
        listOf("learn", "duolingo", "classroom", "school", "course", "udemy", "coursera", "edx") to "education",
        listOf("translate", "dictionary", "language") to "translate",
    )

    fun guess(packageName: String, label: String): String {
        val haystack = "$packageName $label".lowercase()
        for ((keywords, category) in rules) {
            if (keywords.any { haystack.contains(it) }) return category
        }
        return "app"
    }

    fun displayName(key: String): String =
        ALL.firstOrNull { it.first == key }?.second ?: "Generic"

    fun isValid(key: String): Boolean = ALL.any { it.first == key }
}
