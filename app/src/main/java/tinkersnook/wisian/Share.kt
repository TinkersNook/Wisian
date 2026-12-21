package tinkersnook.wisian

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pManager
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Phone-to-phone sharing of maps, markers and the app itself, over a private Wi-Fi network made by the sending phone or over
 * a Wi-Fi network both phones are already on. The sender serves the chosen items over HTTP (on the private network from a
 * local-only hotspot; on a shared network behind a random code in the address, so others on it cannot read them) and shows a code;
 * the receiver scans it with its camera, then taps Receive. Both phones also swap name and key so later positions are known.
 */
object Share {
    private const val PORT = 8080
    private const val LOCATION_OFF = "Sharing needs the phone's Location switched on. Turn Location on, then try again."

    /** What the sender offers. */
    val maps = mutableStateListOf<String>()
    /** Markers (by id) and routes (by file name) chosen to send. */
    val markerIds = mutableStateListOf<Long>()
    val routeNames = mutableStateListOf<String>()
    val withMarkers get() = markerIds.isNotEmpty()
    val withRoutes get() = routeNames.isNotEmpty()
    /** True to send the bus data files (each map's, or the country's, stops, routes and lines). */
    var withBus by mutableStateOf(false)
    /** True to send the train data files (the national railway, stations, timetable and tunnels). */
    var withTrains by mutableStateOf(false)
    val withData get() = withBus || withTrains
    fun clearChoice() { maps.clear(); markerIds.clear(); routeNames.clear(); withBus = false; withTrains = false }
    var withApp by mutableStateOf(false)

    /** Sender state: the hotspot's name and password, the address to open in a browser, and the Wi-Fi join code. */
    var running by mutableStateOf(false)
        private set
    var starting by mutableStateOf(false)
        private set
    var ssid by mutableStateOf("")
        private set
    /** True once another phone has joined the Wi-Fi Direct group (known only on that route). */
    var joined by mutableStateOf(false)
        private set
    /** The Wi-Fi password, shown as text for a phone that cannot scan the code. */
    var password by mutableStateOf("")
        private set
    var address by mutableStateOf("")
        private set
    var qr by mutableStateOf<QrCode?>(null)
        private set
    /** A code that opens the sender's web page, for a phone that does not have the app. */
    var pageQr by mutableStateOf<QrCode?>(null)
        private set

    /** The latest thing to tell the person, for either side. */
    var message by mutableStateOf("")
    var receiving by mutableStateOf(false)
        private set

    /** True while sharing over a Wi-Fi network both phones are on, rather than a private network made by this phone. */
    var onNetwork by mutableStateOf(false)
        private set
    /** The secret part of the address on a shared network; requests without it are refused. Null on the private network. */
    private var token: String? = null

    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var server: ServerSocket? = null

    private fun ctx(): Context = MapStore.appContext()

    // ---- Sender ----

    fun start() {
        if (running || starting) return
        Identity.load()
        joined = false
        starting = true
        message = ""
        val wifi = ctx().getSystemService(WifiManager::class.java)
        val needed = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (ctx().checkSelfPermission(needed) != PackageManager.PERMISSION_GRANTED) {
            starting = false
            message = "Sharing needs the permission to find nearby devices. Allow it, then try again."
            return
        }
        if (ctx().getSystemService(android.location.LocationManager::class.java)?.isLocationEnabled == false) {
            starting = false
            message = LOCATION_OFF
            return
        }
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    @Suppress("DEPRECATION")
                    val c = r.softApConfiguration
                    @Suppress("DEPRECATION")
                    val name = c.ssid ?: ""
                    val pass = c.passphrase ?: ""
                    val type = if (c.securityType == android.net.wifi.SoftApConfiguration.SECURITY_TYPE_WPA3_SAE) "SAE" else "WPA"
                    serve()
                    ssid = name
                    password = pass
                    address = "http://${gatewayAddress() ?: "192.168.43.1"}:$PORT"
                    pageQr = QrCode.encode(address)
                    qr = QrCode.encode("WIFI:T:$type;S:${esc(name)};P:${esc(pass)};;")
                    running = true
                    starting = false
                }

                override fun onStopped() { halt() }

                override fun onFailed(reason: Int) { startDirect("hotspot code $reason") }
            }, Handler(Looper.getMainLooper()))
        } catch (e: SecurityException) {
            starting = false
            message = LOCATION_OFF
        } catch (e: Exception) {
            starting = false
            message = "Could not start sharing: ${e.message ?: "not allowed"}"
        }
    }

    /** Shares over the Wi-Fi network this phone is already on: the other phone must be on it too. Needs no hotspot and no permission. */
    fun startOnNetwork() {
        if (running || starting) return
        Identity.load()
        joined = false
        message = ""
        val ip = lanAddress()
        if (ip == null) { message = "Connect this phone to a Wi-Fi network first, or use Mobile Wi-Fi."; return }
        val secret = java.security.SecureRandom().let { r -> (1..10).map { "abcdefghijkmnpqrstuvwxyz23456789"[r.nextInt(32)] }.joinToString("") }
        token = secret
        try { serve() } catch (e: Exception) { token = null; message = "Could not start sharing: ${e.message ?: "not allowed"}"; return }
        onNetwork = true
        address = "http://$ip:$PORT/$secret"
        pageQr = QrCode.encode(address)
        qr = null; ssid = ""; password = ""
        running = true
    }

    fun stop() = halt()

    /** Opens the phone's Bluetooth sending screen with the app file, so the person only picks the other phone. */
    fun shareAppBluetooth(context: Context) = sendApp(context) { send ->
        val bt = Intent(send).setClassName("com.android.bluetooth", "com.android.bluetooth.opp.BluetoothOppLauncherActivity")
        val direct = runCatching { context.startActivity(bt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!direct) context.startActivity(Intent.createChooser(send, "Share the app").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Opens the phone's own share sheet with the app file, where Quick Share and the other sharing apps are offered. */
    fun shareAppQuick(context: Context) = sendApp(context) { send ->
        context.startActivity(Intent.createChooser(send, "Share the app").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Copies the app file where the share sheet can read it (off the main thread), then hands the share intent to [open]. */
    private fun sendApp(context: Context, open: (Intent) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            val uri = runCatching {
                val dir = context.getExternalFilesDir("logs") ?: context.filesDir
                val copy = File(dir, "Wisian.apk")
                File(context.applicationInfo.sourceDir).copyTo(copy, overwrite = true)
                androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", copy)
            }.getOrNull()
            main.post {
                if (uri == null) { message = "Could not prepare the app to share."; return@post }
                val send = Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { open(send) }
            }
        }.start()
    }

    private var p2p: WifiP2pManager? = null
    private var p2pChannel: WifiP2pManager.Channel? = null

    /** Fallback for phones that cannot run a hotspot: a Wi-Fi Direct group, which the other phone joins like any Wi-Fi network. */
    @Suppress("MissingPermission")
    private fun startDirect(whyFirstFailed: String) {
        val main = Handler(Looper.getMainLooper())
        val manager = ctx().getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        if (manager == null) { starting = false; message = "This phone cannot share over Wi-Fi ($whyFirstFailed)."; return }
        val channel = manager.initialize(ctx(), Looper.getMainLooper(), null)
        p2p = manager; p2pChannel = channel
        fun fail(code: Int) { starting = false; message = "Could not start sharing ($whyFirstFailed, direct code $code). Turn Wi-Fi on, and turn off any hotspot or Wi-Fi Direct, then try again." }
        fun read(tries: Int) {
            manager.requestGroupInfo(channel) { group ->
                val pass = group?.passphrase
                if (group != null && !pass.isNullOrEmpty()) {
                    serve()
                    ssid = group.networkName
                    password = pass
                    address = "http://${gatewayAddress(group.`interface`) ?: "192.168.49.1"}:$PORT"
                    pageQr = QrCode.encode(address)
                    qr = QrCode.encode("WIFI:T:WPA;S:${esc(group.networkName)};P:${esc(pass)};;")
                    running = true
                    starting = false
                    watchJoin(manager, channel)
                } else if (tries > 0) main.postDelayed({ read(tries - 1) }, 500) else fail(-1)
            }
        }
        // A group left over from an earlier try is removed first so a new one can form.
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = create()
            override fun onFailure(r: Int) = create()
            fun create() = manager.createGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = read(8)
                override fun onFailure(reason: Int) = fail(reason)
            })
        })
    }

    /** Checks once a second whether a phone has joined the group, until sharing stops. */
    @Suppress("MissingPermission")
    private fun watchJoin(manager: WifiP2pManager, channel: WifiP2pManager.Channel) {
        val main = Handler(Looper.getMainLooper())
        fun check() {
            if (p2pChannel !== channel || joined) return
            manager.requestGroupInfo(channel) { group ->
                if (group?.clientList?.isNotEmpty() == true) joined = true else main.postDelayed({ check() }, 1000)
            }
        }
        main.postDelayed({ check() }, 1000)
    }

    private fun halt() {
        joined = false
        onNetwork = false
        token = null
        runCatching { server?.close() }
        server = null
        runCatching { reservation?.close() }
        reservation = null
        p2pChannel?.let { c -> runCatching { p2p?.removeGroup(c, null) } }
        p2p = null; p2pChannel = null
        running = false
        starting = false
        qr = null
        pageQr = null
        ssid = ""
        password = ""
        address = ""
    }

    /** Escapes the characters that have a meaning in a Wi-Fi join code. */
    private fun esc(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")

    /** This phone's address on the hotspot or Wi-Fi Direct group it is running, the one the other phone reaches; VPN and mobile-data addresses are never used. */
    private fun gatewayAddress(group: String? = null): String? {
        val found = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrNull() ?: return null
        val own = found.filter { it.isUp && !it.isLoopback }.flatMap { i ->
            i.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { i.name to it.hostAddress }
        }
        fun hotspot(n: String) = n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") || n.startsWith("p2p")
        return (own.firstOrNull { (n, _) -> group != null && n == group } ?: own.firstOrNull { (n, _) -> hotspot(n) })?.second
    }

    /** This phone's address on the Wi-Fi (or wired) network it is connected to, or null when it is on none. */
    private fun lanAddress(): String? {
        val found = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrNull() ?: return null
        return found.filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
            .flatMap { i -> i.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { it.hostAddress } }
            .firstOrNull()
    }

    private fun serve() {
        runCatching { server?.close() }
        val s = ServerSocket(PORT)
        server = s
        Thread {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                Thread { runCatching { c.use { answer(it) } } }.start()
            }
        }.start()
    }

    /** The app file's name, with the time this copy was installed so a phone never reuses an older download. */
    private fun appFileName(): String {
        val t = runCatching { ctx().packageManager.getPackageInfo(ctx().packageName, 0).lastUpdateTime }.getOrDefault(0L)
        return "Wisian-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date(t)) + ".apk"
    }

    private fun offeredData(): List<File> = (if (withBus) DataShare.busFiles(MapStore.dir()) else emptyList()) + (if (withTrains) DataShare.trainFiles(MapStore.dir()) else emptyList())

    private fun offered(): List<File> = MapStore.dir().listFiles { f -> f.isFile && f.name in maps && f.name.endsWith(".map") }?.sortedBy { it.name }.orEmpty()

    private fun answer(c: Socket) {
        val input = BufferedInputStream(c.getInputStream())
        val request = readLine(input)
        while (readLine(input).isNotEmpty()) { /* headers are not needed */ }
        val target = request.split(" ").getOrNull(1) ?: return
        val asked = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        val out = c.getOutputStream()
        fun reply(code: String, type: String, body: ByteArray) {
            out.write("HTTP/1.0 $code\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(body); out.flush()
        }
        // On a shared network every request must carry the secret from the code.
        val secret = token
        val path = when {
            secret == null -> asked
            asked == "/$secret" || asked.startsWith("/$secret/") -> asked.removePrefix("/$secret").ifEmpty { "/" }
            else -> { reply("404 Not Found", "text/plain", "no".toByteArray()); return }
        }
        fun file(f: File, type: String, name: String) {
            out.write("HTTP/1.0 200 OK\r\nContent-Type: $type\r\nContent-Length: ${f.length()}\r\nContent-Disposition: attachment; filename=\"$name\"\r\nConnection: close\r\n\r\n".toByteArray())
            f.inputStream().use { it.copyTo(out) }
            out.flush()
        }
        when {
            path == "/" -> reply("200 OK", "text/html; charset=utf-8", page().toByteArray())
            path == "/list" -> reply("200 OK", "application/json", list().toString().toByteArray())
            path == "/markers.json" && withMarkers -> reply("200 OK", "application/json", Markers.toJson(markerIds.toSet()).toByteArray())
            path == "/routes.json" && withRoutes -> reply("200 OK", "application/json", RouteShare.toJson(routeNames.toList()).toByteArray())
            path == "/hello" -> {
                val q = query.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
                val id = q["id"].orEmpty(); val key = q["key"].orEmpty()
                if (id.isNotEmpty() && key.isNotEmpty()) Identity.remember(id, q["name"].orEmpty(), key)
                reply("200 OK", "text/plain", "ok".toByteArray())
            }
            path.endsWith(".apk") && withApp -> file(File(ctx().applicationInfo.sourceDir), "application/vnd.android.package-archive", appFileName())
            path.startsWith("/data/") -> {
                val name = URLDecoder.decode(path.removePrefix("/data/"), "UTF-8")
                val f = offeredData().firstOrNull { it.name == name }
                if (f != null) file(f, "application/octet-stream", f.name) else reply("404 Not Found", "text/plain", "no".toByteArray())
            }
            path.startsWith("/map/") -> {
                val name = URLDecoder.decode(path.removePrefix("/map/"), "UTF-8")
                val f = offered().firstOrNull { it.name == name }
                if (f != null) file(f, "application/octet-stream", f.name) else reply("404 Not Found", "text/plain", "no".toByteArray())
            }
            else -> reply("404 Not Found", "text/plain", "no".toByteArray())
        }
    }

    private fun readLine(i: InputStream): String {
        val b = StringBuilder()
        while (true) {
            val ch = i.read()
            if (ch < 0 || ch == '\n'.code) break
            if (ch != '\r'.code) b.append(ch.toChar())
        }
        return b.toString()
    }

    private fun list(): JSONObject {
        Identity.load()
        return JSONObject().put("id", Identity.myId).put("name", Identity.alias).put("key", Identity.myKeyText())
            .put("markers", markerIds.size).put("routes", routeNames.size)
            .put("app", withApp)
            .put("data", JSONArray().also { a -> offeredData().forEach { a.put(JSONObject().put("name", it.name).put("size", it.length())) } })
            .put("maps", JSONArray().also { a -> offered().forEach { a.put(JSONObject().put("name", it.name).put("size", it.length())) } })
    }

    /** A plain page for a phone without the app: links to what is on offer. */
    private fun page(): String {
        fun h(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")
        val base = token?.let { "/$it" } ?: ""
        val sb = StringBuilder("<html><head><meta name=viewport content='width=device-width'><title>Wisian</title></head><body style='font-family:sans-serif;font-size:18px;padding:16px'>")
        sb.append("<h2>Shared by ${h(Identity.alias)}</h2>")
        if (withApp) sb.append("<p><a href='$base/${appFileName()}' style='display:block;background:#1a73e8;color:#fff;text-align:center;text-decoration:none;font-size:22px;padding:18px;border-radius:12px'>Get the app</a></p>")
        if (withMarkers) sb.append("<p><a href='$base/markers.json'>Markers</a></p>")
        offered().forEach { sb.append("<p><a href='$base/map/${URLEncoder.encode(it.name, "UTF-8").replace("+", "%20")}'>${h(it.name)}</a></p>") }
        return sb.append("</body></html>").toString()
    }

    // ---- Receiver ----

    /** A Wi-Fi join code read from a QR code: network name, password and whether it is WPA3. */
    class JoinCode(val ssid: String, val pass: String, val wpa3: Boolean)

    /** Reads a standard `WIFI:T:WPA;S:name;P:password;;` code, or null if [text] is not one. */
    fun parseJoin(text: String): JoinCode? {
        if (!text.startsWith("WIFI:")) return null
        val fields = HashMap<String, String>()
        val cur = StringBuilder()
        var key: String? = null
        var i = 5
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == '\\' && i + 1 < text.length -> { cur.append(text[i + 1]); i++ }
                key == null && ch == ':' -> { key = cur.toString(); cur.clear() }
                key != null && ch == ';' -> { fields[key] = cur.toString(); key = null; cur.clear() }
                else -> cur.append(ch)
            }
            i++
        }
        val ssid = fields["S"] ?: return null
        return JoinCode(ssid, fields["P"].orEmpty(), fields["T"] == "SAE")
    }

    /** A code for a Wi-Fi network both phones are on: the sender's address on it and the secret that opens it. */
    class LanCode(val host: String, val port: Int, val token: String)

    /** Reads `http://192.168.1.5:8080/secret` from a code, or null if [text] is not one (only addresses on a private network are accepted). */
    fun parseLan(text: String): LanCode? {
        val m = Regex("""^http://(\d{1,3}(?:\.\d{1,3}){3}):(\d{1,5})/([A-Za-z0-9]{6,32})/?$""").find(text.trim()) ?: return null
        val ip = runCatching { java.net.InetAddress.getByName(m.groupValues[1]) }.getOrNull() as? Inet4Address ?: return null
        val port = m.groupValues[2].toInt()
        return if (ip.isSiteLocalAddress && port in 1..65535) LanCode(m.groupValues[1], port, m.groupValues[3]) else null
    }

    /** Fetches what the sender offers over the Wi-Fi network this phone is on. */
    fun receiveLan(code: LanCode, done: (String) -> Unit) {
        if (receiving) return
        receiving = true
        message = "Connecting to the other phone…"
        val main = Handler(Looper.getMainLooper())
        Thread {
            val text = try { fetchFrom(code.host, code.port, "/" + code.token, javax.net.SocketFactory.getDefault()) }
            catch (e: Exception) { "Could not receive: ${e.message ?: "connection lost"}. Both phones must be on the same Wi-Fi network; a guest network may keep phones apart." }
            main.post { receiving = false; message = text; done(text) }
        }.start()
    }

    /** Joins the network in [code] (the system asks the person once) and fetches what the sender offers. */
    fun receive(code: JoinCode, done: (String) -> Unit) {
        if (receiving) return
        receiving = true
        message = "Joining the other phone…"
        val cm = ctx().getSystemService(ConnectivityManager::class.java)
        val builder = android.net.wifi.WifiNetworkSpecifier.Builder().setSsid(code.ssid)
        if (code.pass.isNotEmpty()) { if (code.wpa3) builder.setWpa3Passphrase(code.pass) else builder.setWpa2Passphrase(code.pass) }
        val request = android.net.NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(builder.build()).build()
        val main = Handler(Looper.getMainLooper())
        var callback: ConnectivityManager.NetworkCallback? = null
        fun finish(text: String) {
            main.post {
                receiving = false; message = text
                callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
                done(text)
            }
        }
        callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                Thread { finish(try { fetchAll(cm, network) } catch (e: Exception) { "Could not receive: ${e.message ?: "connection lost"}" }) }.start()
            }
            override fun onUnavailable() = finish("Could not join the other phone. Check you are close, and try again.")
        }
        try { cm.requestNetwork(request, callback, main, 40000) } catch (e: Exception) { finish("Could not join: ${e.message ?: "not allowed"}") }
    }

    private fun fetchAll(cm: ConnectivityManager, net: android.net.Network): String {
        Identity.load()
        // The address of the other phone is the gateway; it can take a moment to be known after joining.
        var host: String? = null
        for (attempt in 0 until 10) {
            val props = cm.getLinkProperties(net)
            host = props?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
                ?: props?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress?.substringBeforeLast('.')?.plus(".1")
            if (host != null) break
            Thread.sleep(300)
        }
        return fetchFrom(host ?: return "Could not find the other phone.", PORT, "", net.socketFactory)
    }

    /** Fetches everything the sender at [host]:[port] offers; [prefix] starts every path and [sockets] makes the connections. */
    private fun fetchFrom(host: String, port: Int, prefix: String, sockets: javax.net.SocketFactory): String {
        Identity.load()
        fun get(path: String): InputStream {
            val s = sockets.createSocket()
            s.connect(java.net.InetSocketAddress(host, port), 8000)
            s.soTimeout = 15000
            s.getOutputStream().apply { write("GET $prefix$path HTTP/1.0\r\nHost: $host\r\n\r\n".toByteArray()); flush() }
            val i = BufferedInputStream(s.getInputStream())
            val status = readLine(i)
            if (!status.contains(" 200")) { s.close(); throw IllegalStateException("the other phone said no") }
            while (readLine(i).isNotEmpty()) { /* skip headers */ }
            return i
        }
        val info = JSONObject(get("/list").use { it.readBytes().toString(Charsets.UTF_8) })
        val parts = ArrayList<String>()
        if (info.optInt("markers") > 0) {
            val added = Markers.receive(get("/markers.json").use { it.readBytes().toString(Charsets.UTF_8) })
            if (added > 0) parts.add(if (added == 1) "1 marker" else "$added markers")
        }
        if (info.optInt("routes") > 0) {
            val added = RouteShare.receive(get("/routes.json").use { it.readBytes().toString(Charsets.UTF_8) })
            if (added > 0) parts.add(if (added == 1) "1 route" else "$added routes")
        }
        val offeredMaps = info.optJSONArray("maps") ?: JSONArray()
        var mapCount = 0
        for (i in 0 until offeredMaps.length()) {
            val m = offeredMaps.getJSONObject(i)
            val name = m.getString("name")
            val size = m.getLong("size")
            val target = File(MapStore.dir(), File(name).name)
            if (target.exists() && target.length() == size) continue
            message = "Receiving $name…"
            val part = File(target.path + ".part")
            get("/map/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")).use { inp -> part.outputStream().use { inp.copyTo(it) } }
            if (part.length() != size || !part.renameTo(target)) { part.delete(); throw IllegalStateException("$name did not arrive whole") }
            mapCount++
        }
        if (mapCount > 0) { MapStore.refresh(); parts.add(if (mapCount == 1) "1 map" else "$mapCount maps") }
        val offeredData = info.optJSONArray("data") ?: JSONArray()
        var busCount = 0
        var trainCount = 0
        for (i in 0 until offeredData.length()) {
            val m = offeredData.getJSONObject(i)
            val name = File(m.getString("name")).name
            val size = m.getLong("size")
            if (!DataShare.isData(name)) continue
            val dest = File(MapStore.dir(), name)
            if (dest.exists() && dest.length() == size) continue
            message = "Receiving $name…"
            val part = File(dest.path + ".part")
            get("/data/" + URLEncoder.encode(name, "UTF-8").replace("+", "%20")).use { inp -> part.outputStream().use { inp.copyTo(it) } }
            if (part.length() != size || !part.renameTo(dest)) { part.delete(); throw IllegalStateException("$name did not arrive whole") }
            if (DataShare.isBus(name)) busCount++ else trainCount++
        }
        if (busCount + trainCount > 0) BusUpdate.refresh()
        if (busCount > 0) parts.add(if (busCount == 1) "1 bus data file" else "$busCount bus data files")
        if (trainCount > 0) parts.add(if (trainCount == 1) "1 train data file" else "$trainCount train data files")
        val sender = info.optString("name")
        if (info.optString("id").isNotEmpty()) {
            Identity.remember(info.getString("id"), sender, info.getString("key"))
            runCatching {
                get("/hello?id=${enc(Identity.myId)}&name=${enc(Identity.alias)}&key=${enc(Identity.myKeyText())}").close()
            }
        }
        val from = if (sender.isNotBlank()) " from $sender" else ""
        val remembered = if (sender.isNotBlank()) " $sender is remembered, so their positions will show a tick." else ""
        return (if (parts.isEmpty()) "Nothing new$from. You already have everything offered." else "Received " + parts.joinToString(" and ") + from + ".") + remembered
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
