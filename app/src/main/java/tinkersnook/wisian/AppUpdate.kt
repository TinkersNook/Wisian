package tinkersnook.wisian

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import tinkersnook.wisian.engine.AppVersion
import java.io.File
import java.io.IOException
import java.util.Locale

/** A problem with an update that is worded for the person, so it is shown as it is. */
private class UpdateProblem(message: String) : Exception(message)

/**
 * Keeps Wisian up to date from its releases page. About once a day it asks which release is the latest (the tag, such as v1.0.1,
 * names the version); when that is newer than this app it offers the update, downloads Wisian.apk from that release on request and
 * hands it to Android's installer. Android only accepts a file signed with the same key as the installed app.
 */
@SuppressLint("StaticFieldLeak")   // holds only the application context
object AppUpdate {
    private const val REPO = "TinkersNook/Wisian"
    private const val FILE = "Wisian.apk"
    private const val DAY_MS = 24L * 3_600_000L

    /** Whether the app looks for a newer release by itself. */
    var auto by mutableStateOf(true)
        private set
    /** Days between automatic checks: 1, 7 or 30. */
    var everyDays by mutableIntStateOf(1)
        private set
    /** Whether checking and downloading may use mobile data; otherwise only Wi-Fi. */
    var viaMobile by mutableStateOf(false)
        private set
    /** The version of the newest release (such as "1.0.1") when it is newer than this app; empty when there is none. */
    var available by mutableStateOf("")
        private set
    /** What the download or install is doing now; empty when idle. */
    var busy by mutableStateOf("")
        private set
    /** How far the download has got, 0 to 1; 0 when the size is not known. */
    var progress by mutableFloatStateOf(0f)
        private set
    /** Why the last update did not go through, shown on the map card until closed. */
    var failure by mutableStateOf("")
    /** The result of the last check the person asked for, shown in Config. */
    var checked by mutableStateOf("")
        private set

    private var seenTag by mutableStateOf("")
    private var dismissedTag by mutableStateOf("")
    @Volatile private var checking = false

    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("update", Context.MODE_PRIVATE)

    /** The update to offer on the map: the newest version, unless the person said "Not now" to it. */
    val offer: String get() = if (available.isNotEmpty() && dismissedTag != seenTag) available else ""

    fun init(context: Context) {
        app = context.applicationContext
        auto = prefs.getBoolean("auto", true)
        everyDays = prefs.getInt("every", 1)
        viaMobile = prefs.getBoolean("mobile", false)
        seenTag = prefs.getString("seen", "").orEmpty()
        dismissedTag = prefs.getString("dismissed", "").orEmpty()
        File(app.cacheDir, "update").deleteRecursively()
        refresh()
    }

    /** For the install result receiver, which can run in a fresh process. */
    private fun attach(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
    }

    fun saveAuto(on: Boolean) {
        auto = on
        prefs.edit { putBoolean("auto", on) }
    }

    fun saveEvery(days: Int) {
        everyDays = days
        prefs.edit { putInt("every", days) }
    }

    fun saveMobile(on: Boolean) {
        viaMobile = on
        prefs.edit { putBoolean("mobile", on) }
    }

    private fun connectionAllowed() = BusUpdate.mayUse(!viaMobile)

    fun dismiss() {
        dismissedTag = seenTag
        prefs.edit { putString("dismissed", dismissedTag) }
    }

    /** This app's version name, such as "1.0". */
    fun versionName(): String = runCatching { packageInfo().versionName.orEmpty() }.getOrDefault("")

    private fun refresh() {
        available = if (AppVersion.isNewer(seenTag, versionName())) AppVersion.display(seenTag) else ""
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0))
        else app.packageManager.getPackageInfo(app.packageName, 0)

    @Suppress("DEPRECATION")
    private fun archiveInfo(path: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= 33) app.packageManager.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0))
        else app.packageManager.getPackageArchiveInfo(path, 0)

    /** When the app opens: looks for a newer release when [everyDays] have passed since the last check, on a connection the person allowed. A failed or offline check is silent. */
    fun autoCheck() {
        if (!auto || busy.isNotEmpty() || checking) return
        if (System.currentTimeMillis() - prefs.getLong("last_check", 0L) < everyDays * DAY_MS) return
        if (!connectionAllowed()) return
        checkForUpdate(quiet = true)
    }

    /** Asks which release is the latest, in the background. Unless [quiet], the result is put in [checked]. */
    fun checkForUpdate(quiet: Boolean = false) {
        if (checking || busy.isNotEmpty()) return
        if (!quiet && !connectionAllowed()) {
            checked = "Not on Wi-Fi. Connect to Wi-Fi, or allow mobile data above."
            return
        }
        checking = true
        if (!quiet) checked = "Checking…"
        Thread {
            try {
                val tag = latestTag()
                if (tag == null) {
                    if (!quiet) checked = "No release has been published yet."
                } else {
                    seenTag = tag
                    prefs.edit { putString("seen", tag); putLong("last_check", System.currentTimeMillis()) }
                    refresh()
                    if (!quiet) checked = if (available.isNotEmpty()) "Wisian $available is available." else "Wisian is up to date."
                }
            } catch (e: Exception) {
                if (!quiet) checked = "Could not check for updates: " + (if (e is IOException) SecureNet.explain(e) else e.message ?: e.toString())
            } finally {
                checking = false
            }
        }.start()
    }

    /** The tag of the latest release: the "latest" download link redirects to the address of that release's file, which holds the tag. Null when there is no release. */
    private fun latestTag(): String? {
        val c = SecureNet.open("https://github.com/$REPO/releases/latest/download/$FILE")
        c.instanceFollowRedirects = false
        c.requestMethod = "HEAD"
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        try {
            val code = c.responseCode
            if (code in 300..399) return AppVersion.tagFromDownloadAddress(c.getHeaderField("Location").orEmpty())
            if (code == 404) return null
            throw IOException("the server answered $code")
        } finally {
            c.disconnect()
        }
    }

    /** Downloads the update and gives it to Android to install. The result arrives at [UpdateResultReceiver]. */
    fun install() {
        if (busy.isNotEmpty() || seenTag.isEmpty()) return
        failure = ""
        if (!app.packageManager.canRequestPackageInstalls()) {
            failure = "Android needs your permission first. In the screen that opens, switch on Allow from this source, then come back and tap Update again."
            try {
                app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { }
            return
        }
        if (!connectionAllowed()) {
            failure = "Not on Wi-Fi. Connect to Wi-Fi, or allow mobile data in Config under Updates."
            return
        }
        val tag = seenTag
        busy = "Getting Wisian " + AppVersion.display(tag) + "…"
        progress = 0f
        Thread {
            try {
                val file = download(tag)
                val offered = archiveInfo(file.path) ?: throw UpdateProblem("The file that arrived is not an app.")
                if (offered.packageName != app.packageName) throw UpdateProblem("The file that arrived is not Wisian.")
                if (offered.longVersionCode <= packageInfo().longVersionCode) {
                    file.delete()
                    seenTag = ""
                    prefs.edit { putString("seen", "") }
                    refresh()
                    throw UpdateProblem("This is already the newest version.")
                }
                commit(file)
            } catch (e: Exception) {
                busy = ""
                failure = when (e) {
                    is UpdateProblem -> e.message.orEmpty()
                    is IOException -> "Could not get the update: " + SecureNet.explain(e)
                    else -> "The update did not install: " + (e.message ?: e.toString())
                }
            }
        }.start()
    }

    /** Downloads Wisian.apk of release [tag] into the cache folder and returns it. */
    private fun download(tag: String): File {
        val dir = File(app.cacheDir, "update").also { it.mkdirs() }
        val part = File(dir, "$FILE.part")
        val dest = File(dir, FILE)
        val c = SecureNet.open("https://github.com/$REPO/releases/download/" + Uri.encode(tag) + "/$FILE")
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        try {
            val code = c.responseCode
            if (code == 404) throw UpdateProblem("Release $tag has no $FILE attached.")
            if (code != 200) throw IOException("the server answered $code")
            val total = c.contentLengthLong
            part.outputStream().use { out ->
                c.inputStream.use { input ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var shown = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done - shown >= 262_144L) {
                            shown = done
                            busy = "Getting Wisian " + AppVersion.display(tag) + "… " + megabytes(done) + (if (total > 0) " of " + megabytes(total) else "")
                            progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                        }
                    }
                }
            }
            if (total > 0 && part.length() != total) {
                part.delete()
                throw UpdateProblem("The update did not arrive intact. Try again.")
            }
        } finally {
            c.disconnect()
        }
        dest.delete()
        if (!part.renameTo(dest)) throw UpdateProblem("Could not save the update.")
        return dest
    }

    private fun megabytes(bytes: Long): String = String.format(Locale.UK, "%.1f MB", bytes / 1_048_576.0)

    /** Writes [file] into an install session and commits it. Android takes over from here and reports back to [UpdateResultReceiver]. */
    private fun commit(file: File) {
        busy = "Installing…"
        progress = 0f
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        params.setSize(file.length())
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                file.inputStream().use { input ->
                    session.openWrite(FILE, 0, file.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val result = PendingIntent.getBroadcast(
                    app, id, Intent(app, UpdateResultReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** Android's answer to the install: success replaces this app, so only a failure needs showing. */
    fun finished(context: Context, status: Int, text: String) {
        attach(context)
        busy = ""
        if (status == PackageInstaller.STATUS_SUCCESS) return
        failure = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> "The update was cancelled."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android blocked the update. Check that Wisian is allowed to install apps, then try again."
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                "Android would not update this copy with that file: its signing key or version does not match. Install the release copy by hand once."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "There is not enough space on the phone for the update."
            else -> "The update did not install" + if (text.isNotEmpty()) ": $text" else "."
        }
    }
}

/** Receives Android's report on an update install; when Android needs the person's confirmation it opens that screen. */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val text = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val next = confirmation(intent)
            if (next != null) {
                try {
                    context.startActivity(next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return
                } catch (_: Exception) { }
            }
            AppUpdate.finished(context, PackageInstaller.STATUS_FAILURE, "Android could not show its confirmation")
            return
        }
        AppUpdate.finished(context, status, text)
    }

    @Suppress("DEPRECATION")
    private fun confirmation(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
}
