package tinkersnook.wisian

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Sending a position to someone and reading one that arrives. A position travels as a plain sentence plus a geo link:
 * `geo:lat,lon?n=name&u=metres&e=1&i=id&t=minutes&s=signature`. The signature lets a phone that has shared with this one
 * show the position as from a known contact; any other phone shows the name as an unchecked claim.
 */
object LocationShare {
    /** The position as it is sent: where, how sure it is in metres, and whether it is only estimated rather than from satellites. */
    class Fix(val lat: Double, val lon: Double, val errM: Int, val estimated: Boolean)

    /** A position that arrived. [known] is true only when its signature matched a phone met before; [name] is then that phone's own name. */
    class Incoming(
        val lat: Double, val lon: Double, val name: String, val errM: Int?, val estimated: Boolean,
        val sentMinutes: Long?, val known: Boolean, val nearby: Boolean,
    )

    /** This phone's position now, or null before the first one. */
    fun current(): Fix? {
        // The screen state is read first so a screen calling this recomposes when the first position arrives.
        val ui = NavRuntime.ui
        val at = NavRuntime.estimate() ?: return null
        return Fix(at.first, at.second, ui?.errM ?: 0, ui?.stateName != "GNSS")
    }

    /** Five decimals, about a metre: enough for a link, since no fix is better than that. */
    private fun short(v: Double, decimals: Int = 5) = String.format(Locale.US, "%.${decimals}f", v)

    private fun minutesNow() = System.currentTimeMillis() / 60000L

    /**
     * The sentence a person reads, e.g. "Sam's location is north of Church Lane within 25m. Nearest GPS coordinates: 50.123456°N, 0.234567°E."
     */
    fun sentence(f: Fix, place: Surroundings.Place? = null): String {
        Identity.load()
        val who = Identity.alias.trim().let { if (it.isEmpty()) "My" else "$it's" }
        val road = place?.road
        val gap = if (place != null && road != null && !place.onRoad) place.roadDistM else 0
        val metres = gap + if (f.errM > 0) max(f.errM, 5) else 0
        val within = if (metres > 0) "within ${(metres + 4) / 5 * 5}m" else ""
        val side = place?.bearingWords.orEmpty()
        val offCentre = place != null && place.roadDistM >= 10 && side.isNotEmpty()
        val at = when {
            road == null -> ""
            offCentre -> "$side of $road"
            place.onRoad -> "on $road"
            else -> "near $road"
        }
        val head = listOf(at, within).filter { it.isNotEmpty() }.joinToString(" ")
        // Hemisphere letters stop messengers reading the two numbers as a phone number.
        val coords = "${short(abs(f.lat), 6)}°${if (f.lat < 0) "S" else "N"}, ${short(abs(f.lon), 6)}°${if (f.lon < 0) "W" else "E"}"
        val landmark = place?.landmark?.let { " Near $it." }.orEmpty()
        val estimated = if (f.estimated) " (estimated)" else ""
        val grid = tinkersnook.wisian.engine.GridRef.format(f.lat, f.lon)?.let { " Map reference: $it." }.orEmpty()
        return "$who location${if (head.isEmpty()) "" else " is $head"}.$landmark Nearest GPS coordinates: $coords$estimated.$grid"
    }

    /** The geo link: position, name, accuracy in metres, whether estimated, and the minute sent. The message app already says who it is from, so it is not signed. */
    fun link(f: Fix): String {
        Identity.load()
        val name = Identity.alias.trim()
        val u = if (f.errM > 0) max(f.errM, 5).toString() else ""
        val sb = StringBuilder("geo:").append(short(f.lat)).append(',').append(short(f.lon)).append('?')
        if (name.isNotEmpty()) sb.append("n=").append(Uri.encode(name)).append('&')
        if (u.isNotEmpty()) sb.append("u=").append(u).append('&')
        if (f.estimated) sb.append("e=1&")
        return sb.append("t=").append(minutesNow().toString(36)).toString()
    }

    /** The fields of a nearby broadcast: position, accuracy, name, id, time and signature, as in [link]. */
    fun fields(f: Fix): Map<String, String> {
        Identity.load()
        val lat = short(f.lat); val lon = short(f.lon)
        val name = Identity.alias.trim().replace("|", " ")
        val t = minutesNow().toString(36)
        val u = if (f.errM > 0) max(f.errM, 5).toString() else ""
        return linkedMapOf("a" to lat, "o" to lon, "u" to u, "e" to if (f.estimated) "1" else "0", "t" to t, "n" to name, "i" to Identity.shortId(), "s" to Identity.sign(payload(lat, lon, t, u, name)))
    }

    /** Reads the fields of a nearby broadcast; the sender shows as known only when its signature matches a phone met before. */
    fun fromFields(m: Map<String, String>): Incoming? {
        Identity.load()
        val lat = m["a"]?.toDoubleOrNull() ?: return null
        val lon = m["o"]?.toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val name = m["n"].orEmpty(); val t = m["t"].orEmpty(); val u = m["u"].orEmpty()
        val signer = m["i"]?.let { id -> m["s"]?.let { sig -> Identity.verify(id, payload(m["a"]!!, m["o"]!!, t, u, name), sig) } }
        return Incoming(lat, lon, signer?.name ?: name, u.toIntOrNull(), m["e"] == "1", t.toLongOrNull(36), signer != null, nearby = true)
    }

    private fun payload(lat: String, lon: String, t: String, u: String, name: String) = "$lat,$lon,$t,$u,$name"

    fun messageText(f: Fix, place: Surroundings.Place? = null) = sentence(f, place) + "\n\n" + link(f)

    /** Offers the position to any messaging app on the phone. */
    fun sendMessage(context: Context, f: Fix, place: Surroundings.Place? = null, picture: android.graphics.Bitmap? = null) {
        val send = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, messageText(f, place))
        val uri = picture?.let { share(context, it) }
        if (uri != null) {
            send.setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = android.content.ClipData.newRawUri("", uri)
        } else {
            send.type = "text/plain"
        }
        val chooser = Intent.createChooser(send, "Send my location").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (uri != null) chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(chooser) }
    }

    /** Saves the picture where the messaging app can read it; null if it cannot be shared (the message then goes without it). */
    private fun share(context: Context, picture: android.graphics.Bitmap): Uri? = runCatching {
        // The app's file provider covers the logs folder only, so the picture is saved there.
        val dir = context.getExternalFilesDir("logs") ?: context.filesDir
        val file = java.io.File(dir, "location.png")
        file.outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    }.getOrNull()

    /** Opens a new text message with the position ready to send; the person picks who to send it to. */
    fun sendSms(context: Context, f: Fix, place: Surroundings.Place? = null) {
        val sms = Intent(Intent.ACTION_SENDTO, "smsto:".toUri()).putExtra("sms_body", messageText(f, place))
        runCatching { context.startActivity(sms.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private val QUERY_POINT = Regex("""^\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*(?:\((.*)\))?\s*$""")

    /** Reads a geo link: this app's own form, or the common `geo:0,0?q=lat,lon(label)` form other apps use. Null if it holds no position. */
    fun parse(uri: Uri): Incoming? {
        if (uri.scheme != "geo") return null
        val text = uri.schemeSpecificPart ?: return null
        val head = text.substringBefore('?').substringBefore(';')
        val params = text.substringAfter('?', "").split('&').filter { '=' in it }
            .associate { Uri.decode(it.substringBefore('=')) to Uri.decode(it.substringAfter('=')) }
        var parts = head.split(',').map { it.trim() }
        var label = ""
        var lat = parts.getOrNull(0)?.toDoubleOrNull()
        var lon = parts.getOrNull(1)?.toDoubleOrNull()
        if ((lat == null || lon == null || (lat == 0.0 && lon == 0.0)) && params["q"] != null) {
            val m = QUERY_POINT.find(params["q"]!!) ?: return null
            parts = listOf(m.groupValues[1], m.groupValues[2])
            lat = parts[0].toDoubleOrNull(); lon = parts[1].toDoubleOrNull()
            label = m.groupValues[3]
        }
        if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val claimed = params["n"] ?: label
        val t = params["t"]
        val u = params["u"] ?: ""
        val signer = params["i"]?.let { id -> params["s"]?.let { s -> Identity.verify(id, payload(parts[0], parts[1], t ?: "", u, claimed), s) } }
        return Incoming(
            lat, lon, signer?.name ?: claimed, u.toIntOrNull(), params["e"] == "1",
            t?.toLongOrNull(36), signer != null, nearby = false,
        )
    }

    /** Someone's name and key, offered so their positions show as from a known contact. */
    class Hello(val id: String, val name: String, val keyText: String)

    /** The introduction link and the sentence round it, from this phone. */
    fun helloText(): String {
        Identity.load()
        val name = Identity.alias.trim()
        val link = "geo:0,0?hello=1&n=" + Uri.encode(name) + "&k=" + Identity.myKeyText()
        return "My Wisian name is: $name. You can use the link below to share it with Wisian, or copy it and then open the app.\n\n$link"
    }

    /** Offers the introduction to one contact by text message, or to any messaging app when [number] is null. */
    fun sendHello(context: Context, number: String?) {
        val intent = if (number != null) Intent(Intent.ACTION_SENDTO, ("smsto:" + Uri.encode(number)).toUri()).putExtra("sms_body", helloText())
        else Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, helloText()), "Share my name")
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private val GEO_LINK = Regex("""geo:[^\s<>"]+""")

    /** Finds a geo link inside shared or pasted message text and takes it as [receive] does. */
    fun receiveText(text: String?): Boolean = findLink(text)?.let { receive(it.toUri()) } ?: false

    /** The first Wisian-style geo link inside [text] (one with a name, accuracy, time or introduction), or null. */
    fun findLink(text: String?): String? {
        val link = text?.let { GEO_LINK.find(it)?.value }?.trimEnd('.', ',', ')') ?: return null
        return link.takeIf { "t=" in it || "hello=1" in it }
    }

    /** Takes a geo link that opened the app; returns true if it held a position or an introduction, which is then shown. */
    fun receive(uri: Uri): Boolean {
        Identity.load()
        if (uri.scheme == "geo") {
            val q = uri.schemeSpecificPart.substringAfter('?', "").split('&').filter { '=' in it }
                .associate { Uri.decode(it.substringBefore('=')) to Uri.decode(it.substringAfter('=')) }
            val keyText = q["k"].orEmpty()
            if (q["hello"] == "1" && Identity.idForKey(keyText).isNotEmpty()) {
                NavRuntime.hello = Hello(Identity.idForKey(keyText), q["n"].orEmpty(), keyText)
                NavRuntime.goToTab = 0
                return true
            }
        }
        val position = parse(uri) ?: return false
        NavRuntime.incoming = position
        NavRuntime.goToTab = 0
        return true
    }

    /** How long ago a position was sent, e.g. "3 minutes ago"; empty when it carries no time. */
    fun ago(p: Incoming): String {
        val sent = p.sentMinutes ?: return ""
        val m = (minutesNow() - sent).coerceAtLeast(0)
        return when {
            m < 1 -> "just now"
            m == 1L -> "1 minute ago"
            m < 120 -> "$m minutes ago"
            else -> "${m / 60} hours ago"
        }
    }
}
