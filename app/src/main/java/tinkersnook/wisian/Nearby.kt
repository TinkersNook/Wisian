package tinkersnook.wisian

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ln

/**
 * Broadcasting the person's position to phones nearby and listening for theirs, over Wi-Fi Direct service discovery:
 * no joining, no internet. The position travels in the service's text record and is refreshed every 30 seconds. Unless
 * Anyone nearby is on it is scrambled: for Contacts, so only the phones whose public keys this phone holds can open it;
 * for Group, with a key made from the group code. With Anyone nearby on it is sent in the clear.
 */
object Nearby {
    private const val SERVICE = "_gnssbridge._tcp"
    private const val REFRESH_MS = 30_000L
    private const val ON_MS = 10 * 60_000L
    private const val HEARD_KEEP_MS = 30 * 60_000L
    private const val CHUNK = 200
    private const val MAX_CONTACTS = 4
    private const val PBKDF2_ROUNDS = 200_000
    private const val CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    private val FIELDS = listOf("a", "o", "u", "e", "t", "n", "s")
    private val crypto = Executors.newSingleThreadExecutor()
    private val groupKeys = HashMap<String, SecretKeySpec>()

    /** How long a broadcast runs. */
    const val ONCE = 0
    const val UNTIL_STOPPED = 1
    const val BEACON = 2

    /** A phone heard nearby: its latest position and when it was heard. */
    class Heard(val key: String, val position: LocationShare.Incoming, val heardAt: Long)

    val heard = mutableStateListOf<Heard>()
    var contacts by mutableStateOf(true)
    var group by mutableStateOf(false)
    var anyone by mutableStateOf(true)
    var groupCode by mutableStateOf("")
    var mode by mutableIntStateOf(ONCE)
    var broadcasting by mutableStateOf(false)
        private set
    var onAir by mutableStateOf(false)
        private set
    var looking by mutableStateOf(false)
        private set
    var status by mutableStateOf("")

    private val main = Handler(Looper.getMainLooper())
    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var service: WifiP2pDnsSdServiceInfo? = null
    private var phaseEnd = 0L
    private var lookEnd = 0L
    private var wake: PowerManager.WakeLock? = null

    /** True while the app is on screen. A broadcast keeps the sensing service alive when it is not. */
    @Volatile var appVisible = true

    private fun tickIntent() = android.app.PendingIntent.getService(
        ctx(), 2, Intent(ctx(), NavService::class.java).setAction(NavService.ACTION_BROADCAST_TICK), android.app.PendingIntent.FLAG_IMMUTABLE)

    /** The alarm for the next refresh has gone off. */
    fun onAlarm() { if (broadcasting) tick.run() }

    private fun ctx(): Context = MapStore.appContext()

    private fun open(): Boolean {
        if (channel == null) {
            val m = ctx().getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager ?: return false
            manager = m
            channel = m.initialize(ctx(), Looper.getMainLooper(), null)
        }
        return channel != null
    }

    private fun closeIfIdle() {
        if (broadcasting || looking) return
        channel = null; manager = null
    }

    // ---- Broadcast ----

    /** A random group code of ten letters and numbers, about 50 bits: strong enough to share by word of mouth. */
    fun suggestCode(): String { val r = SecureRandom(); return String(CharArray(10) { CODE_ALPHABET[r.nextInt(CODE_ALPHABET.length)] }) }

    /** True when [code] is easy to guess: few different characters or few possibilities in total. */
    fun codeIsWeak(code: String): Boolean {
        val pool = (if (code.any { it.isDigit() }) 10 else 0) + (if (code.any { it.isLetter() }) 26 else 0)
        // Repeated characters add almost nothing, so only the different ones count.
        return pool == 0 || code.toSet().size * ln(pool.toDouble()) / ln(2.0) < 40
    }

    fun startBroadcast() {
        if (broadcasting) return
        if (!(contacts || group || anyone)) { status = "Choose who can see it."; return }
        if (group && groupCode.isEmpty()) { status = "Enter the group code, or tap Suggest a code."; return }
        if (!anyone && contacts && !group && Identity.contacts.isEmpty()) { status = "You have no contacts yet. Share with a phone first, or turn on Anyone nearby."; return }
        if (LocationShare.current() == null) { status = "There is no position yet. Hold the target button to set one."; return }
        if (!open()) { status = "This phone cannot broadcast to nearby phones."; return }
        broadcasting = true
        onAir = true
        phaseEnd = if (mode == UNTIL_STOPPED) Long.MAX_VALUE else System.currentTimeMillis() + ON_MS
        status = ""
        ensureService()
        NavService.instance?.refreshNotification()
        tick.run()
    }

    /** Broadcasting needs the sensing service, which keeps the app running with the screen off. */
    private fun ensureService() {
        if (NavService.instance != null) return
        runCatching { androidx.core.content.ContextCompat.startForegroundService(ctx(), Intent(ctx(), NavService::class.java)) }
    }

    /** Runs [tick] again in [ms], waking the phone if it is asleep. */
    private fun scheduleTick(ms: Long) {
        val alarms = ctx().getSystemService(AlarmManager::class.java)
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + ms, tickIntent())
    }

    private fun cancelTick() {
        ctx().getSystemService(AlarmManager::class.java).cancel(tickIntent())
    }

    /** Keeps the phone awake briefly while a position is scrambled and announced. Needs the WAKE_LOCK permission; without it the broadcast still runs. */
    private fun holdAwake() {
        runCatching {
            val lock = wake ?: ctx().getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gnssbridge:broadcast").also { wake = it }
            lock.acquire(15_000L)
        }
    }

    fun stopBroadcast() {
        broadcasting = false
        onAir = false
        cancelTick()
        withdraw()
        status = "Stopped."
        closeIfIdle()
        NavService.instance?.broadcastEnded()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!broadcasting) return
            val now = System.currentTimeMillis()
            if (onAir && now >= phaseEnd) {
                if (mode == BEACON) { withdraw(); onAir = false; phaseEnd = now + offMs() }
                else { stopBroadcast(); status = "Finished."; return }
            } else if (!onAir && now >= phaseEnd) {
                onAir = true; phaseEnd = now + ON_MS
            }
            if (onAir) { holdAwake(); publish() }
            // While resting, sleep until the beacon is next due rather than waking every refresh.
            scheduleTick(if (onAir) minOf(REFRESH_MS, maxOf(1_000L, phaseEnd - System.currentTimeMillis())) else maxOf(1_000L, phaseEnd - System.currentTimeMillis()))
        }
    }

    /** Minutes the beacon stays quiet: longer as the battery drops (30 below half, 60 below a quarter). */
    private fun offMs(): Long {
        val pct = ctx().getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return (if (pct in 0..24) 60L else if (pct in 25..49) 30L else 10L) * 60_000L
    }

    /** Minutes until a beacon next goes on air, or 0 when it is on air or not a beacon. */
    fun beaconWaitMinutes(): Int = if (broadcasting && mode == BEACON && !onAir) ((phaseEnd - System.currentTimeMillis()) / 60_000L + 1).toInt().coerceAtLeast(1) else 0

    private fun publish() {
        val m = manager ?: return
        val c = channel ?: return
        val fix = LocationShare.current() ?: return
        // Key work can take a moment, so it is done off the main thread.
        crypto.execute {
            val fields = LocationShare.fields(fix)
            val flags = (if (contacts) "c" else "") + (if (group) "g" else "") + (if (anyone) "a" else "")
            val record = HashMap<String, String>()
            record["w"] = flags
            if (anyone) record.putAll(fields)
            else runCatching {
                val text = FIELDS.joinToString("|") { fields[it].orEmpty() }
                record["i"] = Identity.shortId()
                if (contacts && Identity.contacts.isNotEmpty()) putChunked(record, "xc", sealForContacts(text))
                if (group) putChunked(record, "xg", scramble(text, groupKey(groupCode)))
            }.onFailure { main.post { status = "Could not scramble the position." }; return@execute }
            main.post { announce(m, c, record) }
        }
    }

    @Suppress("MissingPermission")
    private fun announce(m: WifiP2pManager, c: WifiP2pManager.Channel, record: Map<String, String>) {
        if (!broadcasting) return
        val info = WifiP2pDnsSdServiceInfo.newInstance("gnssb" + Identity.myId, SERVICE, record)
        fun add() = m.addLocalService(c, info, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { service = info }
            override fun onFailure(reason: Int) { status = "Could not broadcast (code $reason). Turn Wi-Fi on and try again." }
        })
        val old = service
        if (old != null) m.removeLocalService(c, old, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = add()
            override fun onFailure(reason: Int) = add()
        }) else add()
    }

    private fun withdraw() {
        val m = manager ?: return
        val c = channel ?: return
        service?.let { m.removeLocalService(c, it, null) }
        service = null
    }

    // ---- Group scrambling ----

    // ---- Scrambling ----

    private fun gcm(mode: Int, key: SecretKeySpec, iv: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(128, iv)) }

    /** [data] sealed under [key]: a fresh nonce, then the scrambled bytes. */
    private fun seal(data: ByteArray, key: SecretKeySpec): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        return iv + gcm(Cipher.ENCRYPT_MODE, key, iv).doFinal(data)
    }

    private fun open(sealed: ByteArray, key: SecretKeySpec): ByteArray? = runCatching {
        gcm(Cipher.DECRYPT_MODE, key, sealed.copyOfRange(0, 12)).doFinal(sealed, 12, sealed.size - 12)
    }.getOrNull()

    private fun scramble(text: String, key: SecretKeySpec): String = Base64.encodeToString(seal(text.toByteArray(), key), Base64.NO_WRAP)

    private fun unscramble(text: String, key: SecretKeySpec): String? = runCatching { open(Base64.decode(text, Base64.NO_WRAP), key)?.let { String(it) } }.getOrNull()

    /** The key for a group code: slow to work out on purpose, so trying many codes is slow too. */
    private fun groupKey(code: String): SecretKeySpec = synchronized(groupKeys) {
        groupKeys.getOrPut(code) {
            val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            SecretKeySpec(f.generateSecret(PBEKeySpec(code.toCharArray(), "gnssbridge-group".toByteArray(), PBKDF2_ROUNDS, 256)).encoded, "AES")
        }
    }

    /** A key made from the secret two phones agree on with their key pairs. */
    private fun agreed(own: PrivateKey, other: PublicKey): SecretKeySpec {
        val secret = KeyAgreement.getInstance("ECDH").apply { init(own); doPhase(other, true) }.generateSecret()
        return SecretKeySpec(MessageDigest.getInstance("SHA-256").digest("gnssbridge:contacts:".toByteArray() + secret), "AES")
    }

    /**
     * [text] for the contacts: sealed once under a fresh key, and that key sealed for each contact (up to a few) under a
     * secret agreed between a one-off key pair and the contact's public key. Layout: one-off public key (65 bytes), the
     * number of contacts, the 44-byte wrapped keys, then the sealed text.
     */
    private fun sealForContacts(text: String): String {
        val cek = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val eph = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val targets = Identity.contacts.take(MAX_CONTACTS)
        var out = Identity.rawOf(eph.public) + byteArrayOf(targets.size.toByte())
        for (t in targets) out += seal(cek, agreed(eph.private, t.pub))
        out += seal(text.toByteArray(), SecretKeySpec(cek, "AES"))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun openFromContact(encoded: String): String? = runCatching {
        val all = Base64.decode(encoded, Base64.NO_WRAP)
        val eph = Identity.publicFrom(all.copyOfRange(0, 65)) ?: return@runCatching null
        val n = all[65].toInt()
        val key = agreed(Identity.myPrivate(), eph)
        val blob = all.copyOfRange(66 + 44 * n, all.size)
        for (i in 0 until n) {
            val cek = open(all.copyOfRange(66 + 44 * i, 66 + 44 * (i + 1)), key) ?: continue
            return@runCatching open(blob, SecretKeySpec(cek, "AES"))?.let { String(it) }
        }
        null
    }.getOrNull()

    /** A long value split over [name]0, [name]1, … because one text record entry is short. */
    private fun putChunked(record: MutableMap<String, String>, name: String, value: String) {
        value.chunked(CHUNK).forEachIndexed { i, part -> record["$name$i"] = part }
    }

    private fun getChunked(record: Map<String, String>, name: String): String? {
        if (record["${name}0"] == null) return null
        val sb = StringBuilder()
        var i = 0
        while (record["$name$i"] != null) { sb.append(record["$name$i"]); i++ }
        return sb.toString()
    }

    // ---- Look for phones ----

    /** Listens for broadcasts for [minutes], keeping the positions heard. */
    @Suppress("MissingPermission")
    fun startLooking(minutes: Int) {
        lookEnd = System.currentTimeMillis() + minutes * 60_000L
        if (looking) return
        if (!open()) { status = "This phone cannot look for nearby phones."; return }
        val m = manager ?: return
        val c = channel ?: return
        looking = true
        status = ""
        if (groupCode.isNotEmpty()) crypto.execute { groupKey(groupCode) }
        m.setDnsSdResponseListeners(c, { _, _, _ -> }) { domain, record, device ->
            if (domain.contains("gnssbridge")) onRecord(record, device.deviceAddress.orEmpty())
        }
        m.clearServiceRequests(c, null)
        m.addServiceRequest(c, WifiP2pDnsSdServiceRequest.newInstance(), object : WifiP2pManager.ActionListener {
            override fun onSuccess() = discover()
            override fun onFailure(reason: Int) { looking = false; status = "Could not look for phones (code $reason). Turn Wi-Fi on and try again." }
        })
    }

    fun stopLooking() {
        looking = false
        main.removeCallbacks(discoverTick)
        channel?.let { manager?.clearServiceRequests(it, null) }
        closeIfIdle()
    }

    private val discoverTick = Runnable { discover() }

    @Suppress("MissingPermission")
    private fun discover() {
        if (!looking) return
        if (System.currentTimeMillis() >= lookEnd) { stopLooking(); status = "Finished looking."; return }
        val m = manager ?: return
        val c = channel ?: return
        m.discoverServices(c, null)
        heard.removeAll { System.currentTimeMillis() - it.heardAt > HEARD_KEEP_MS }
        main.postDelayed(discoverTick, 20_000L)
    }

    private fun onRecord(record: Map<String, String>, device: String) = crypto.execute {
        val sealedContacts = getChunked(record, "xc")
        val sealedGroup = getChunked(record, "xg")
        val fields: Map<String, String> = if (sealedContacts == null && sealedGroup == null) record else {
            val text = sealedContacts?.let { openFromContact(it) }
                ?: sealedGroup?.takeIf { groupCode.isNotEmpty() }?.let { unscramble(it, groupKey(groupCode)) }
                ?: return@execute
            val parts = text.split("|")
            if (parts.size != FIELDS.size) return@execute
            FIELDS.zip(parts).toMap() + ("i" to record["i"].orEmpty())
        }
        val position = LocationShare.fromFields(fields) ?: return@execute
        val key = fields["i"]?.takeIf { it.isNotEmpty() } ?: device
        val now = System.currentTimeMillis()
        main.post {
            heard.removeAll { it.key == key }
            heard.add(0, Heard(key, position, now))
        }
    }
}
