package tinkersnook.wisian

import android.content.Context
import android.provider.Settings
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Who this phone says it is, and the phones it has met. Each phone has an elliptic-curve key pair (P-256): the private
 * key never leaves the phone, the public key is handed out freely. The id is a hash of the public key, so an id cannot
 * be claimed with someone else's key. A position signed with the private key is known to come from the phone whose
 * public key was remembered when names were swapped.
 */
object Identity {
    /** A phone met before: its id, the name this phone gives it, and its public key. */
    class Contact(val id: String, val name: String, val pubText: String, val pub: PublicKey)

    private const val PREFS = "identity"
    private val SPKI_PREFIX = byteArrayOf(0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01, 0x06, 0x08, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00)
    private const val URL_SAFE = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
    private var loaded = false
    private var priv: PrivateKey? = null
    private var pubText = ""

    /** The phones met, for showing and editing. */
    val contacts = mutableStateListOf<Contact>()

    /** The name sent with this phone's positions: the person's own, or the phone's name when it has one in it. */
    var alias by mutableStateOf("")
        private set

    /** This phone's id: a hash of its public key. */
    var myId = ""
        private set

    private fun prefs() = MapStore.appContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun idOf(pub: ByteArray) = MessageDigest.getInstance("SHA-256").digest(pub).copyOf(8).joinToString("") { "%02x".format(it) }

    fun publicFrom(raw: ByteArray): PublicKey? = runCatching {
        if (raw.size != 65 || raw[0] != 4.toByte()) null else KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(SPKI_PREFIX + raw))
    }.getOrNull()

    /** The 65-byte point of [key], the part that is shared. */
    fun rawOf(key: PublicKey): ByteArray = key.encoded.takeLast(65).toByteArray()

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        val p = prefs()
        if (!p.contains("priv")) {
            // First run, or keys from before public-key identity: make a key pair; phones met earlier must swap names again.
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            p.edit {
                remove("id"); remove("key"); remove("contacts")
                putString("priv", Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP))
                putString("pub", Base64.encodeToString(rawOf(pair.public), URL_SAFE))
            }
        }
        priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(p.getString("priv", ""), Base64.NO_WRAP)))
        pubText = p.getString("pub", "") ?: ""
        myId = idOf(Base64.decode(pubText, URL_SAFE))
        alias = p.getString("alias", null) ?: nameFromDevice()
        contacts.clear()
        contacts.addAll(readContacts(p.getString("contacts", "[]") ?: "[]"))
    }

    fun rename(name: String) {
        alias = name.take(24)
        prefs().edit { putString("alias", alias) }
    }

    /** The owner's name from a device name such as "Sam's Galaxy", or empty when the device name holds none. */
    private fun nameFromDevice(): String {
        val raw = runCatching { Settings.Global.getString(MapStore.appContext().contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull().orEmpty()
        return Regex("^(.+?)['’]s\\b").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
    }

    /** This phone's public key as text, for handing to a phone it shares with. */
    fun myKeyText(): String = pubText

    /** The id that goes with the public key in [keyText], or empty if it is not a valid key. */
    fun idForKey(keyText: String): String = runCatching { idOf(Base64.decode(keyText, URL_SAFE)) }.getOrDefault("")

    /** The short form of this phone's id carried in links and broadcasts. */
    fun shortId(): String = myId.take(8)

    /** This phone's private key, for agreeing a secret with another phone. Never sent anywhere. */
    fun myPrivate(): PrivateKey = priv!!

    /** The public key in [text], or null if it is not a valid one. */
    fun publicFromText(text: String): PublicKey? = runCatching { publicFrom(Base64.decode(text, URL_SAFE)) }.getOrNull()

    /** Keeps a phone met while sharing, replacing an earlier entry with the same id. False when [id] does not match [keyText]. */
    @Synchronized
    fun remember(id: String, name: String, keyText: String): Boolean {
        val raw = runCatching { Base64.decode(keyText, URL_SAFE) }.getOrNull() ?: return false
        val pub = publicFrom(raw) ?: return false
        if (id != idOf(raw) || id == myId) return false
        val others = contacts.filter { it.id != id }
        // Two different phones with the same name get a number so they can be told apart here.
        var label = name.ifBlank { "Someone" }
        var n = 2
        while (others.any { it.name == label }) { label = "$name ($n)"; n++ }
        contacts.clear()
        contacts.addAll(others + Contact(id, label, Base64.encodeToString(raw, URL_SAFE), pub))
        saveContacts()
        return true
    }

    /** Changes the name this phone shows for a contact. */
    @Synchronized
    fun renameContact(id: String, name: String) {
        val i = contacts.indexOfFirst { it.id == id }
        if (i < 0 || name.isBlank()) return
        val c = contacts[i]
        contacts[i] = Contact(c.id, name.trim().take(24), c.pubText, c.pub)
        saveContacts()
    }

    /** Forgets a contact: its positions show as from someone unknown again. */
    @Synchronized
    fun forget(id: String) {
        contacts.removeAll { it.id == id }
        saveContacts()
    }

    private fun saveContacts() {
        val a = JSONArray()
        for (c in contacts) a.put(JSONObject().put("id", c.id).put("name", c.name).put("pub", c.pubText))
        prefs().edit { putString("contacts", a.toString()) }
    }

    private fun readContacts(text: String): List<Contact> {
        val a = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val pub = publicFromText(o.optString("pub")) ?: return@mapNotNull null
            Contact(o.optString("id"), o.optString("name"), o.optString("pub"), pub)
        }
    }

    /** A signature of [payload] made with this phone's private key. */
    fun sign(payload: String): String {
        val s = Signature.getInstance("SHA256withECDSA").apply { initSign(priv!!); update(payload.toByteArray()) }
        return Base64.encodeToString(s.sign(), URL_SAFE)
    }

    /** The phone [id] when [signature] is its signature of [payload], else null. */
    fun verify(id: String, payload: String, signature: String): Contact? {
        val c = contacts.firstOrNull { id.length >= 8 && it.id.startsWith(id) } ?: return null
        val ok = runCatching {
            Signature.getInstance("SHA256withECDSA").apply { initVerify(c.pub); update(payload.toByteArray()) }.verify(Base64.decode(signature, URL_SAFE))
        }.getOrDefault(false)
        return if (ok) c else null
    }
}
