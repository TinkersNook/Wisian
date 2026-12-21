package tinkersnook.wisian

import android.annotation.SuppressLint
import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Network connections for maps and elevation. Certificates are checked normally against the phone's trusted
 * authorities, and, if that fails, against a bundled list of current public authorities (res/raw/extra_roots.pem),
 * so a phone with an out-of-date list still connects. Nothing is ever accepted without a valid chain and host name.
 */
@SuppressLint("StaticFieldLeak")   // holds only the application context
object SecureNet {
    private const val AGENT = "Mozilla/5.0 (Android) Wisian"
    private lateinit var app: Context

    /** The certificate chain of the last rejected server, for showing why a connection failed. */
    @Volatile var lastChain: String = ""

    fun init(context: Context) {
        app = context.applicationContext
    }

    private val factory: SSLSocketFactory? by lazy { runCatching { build() }.getOrNull() }

    private fun manager(keys: KeyStore?): X509TrustManager {
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        f.init(keys)
        return f.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    @SuppressLint("CustomX509TrustManager")   // adds bundled roots that older phones lack; the system store is still tried first
    private fun build(): SSLSocketFactory {
        val system = manager(null)
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        app.resources.openRawResource(R.raw.extra_roots).use { input ->
            var n = 0
            for (c in CertificateFactory.getInstance("X.509").generateCertificates(input)) store.setCertificateEntry("extra" + n++, c)
        }
        val extra = manager(store)
        val both = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                try {
                    system.checkServerTrusted(chain, authType)
                } catch (e: CertificateException) {
                    lastChain = describe(chain)
                    extra.checkServerTrusted(chain, authType)
                    lastChain = ""
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers + extra.acceptedIssuers
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(both), null) }.socketFactory
    }

    private fun describe(chain: Array<X509Certificate>): String {
        fun cn(p: String) = Regex("CN=([^,]+)").find(p)?.groupValues?.get(1) ?: p.take(40)
        return chain.size.toString() + " certificate(s): " +
            chain.joinToString(" > ") { cn(it.subjectX500Principal.name) + " (issued by " + cn(it.issuerX500Principal.name) + ")" }
    }

    /** Opens [url]; the caller sets timeouts and reads it. */
    fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        if (c is HttpsURLConnection) factory?.let { c.sslSocketFactory = it }
        c.setRequestProperty("User-Agent", AGENT)
        return c
    }

    /** Whether the phone is on Wi-Fi or mobile data at all, without any traffic; null if the phone will not say. Android's own "reaches the internet" flag is deliberately not used. */
    fun hasConnection(): Boolean? = try {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.activeNetwork != null
    } catch (e: Exception) { null }

    /** True if [url] answers a request for its headers only, with any status. */
    fun answers(url: String): Boolean = try {
        val c = open(url)
        c.requestMethod = "HEAD"
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.responseCode
        c.disconnect()
        true
    } catch (e: Exception) { false }

    /** A short reason for a failed connection. */
    fun explain(e: Exception): String =
        if (e is SSLException) "the secure connection was rejected" + (lastChain.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: "")
        else e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
}
