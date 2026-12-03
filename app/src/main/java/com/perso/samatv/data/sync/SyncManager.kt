package com.perso.samatv.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.perso.samatv.data.FavoriteEntry
import com.perso.samatv.data.LibraryStore
import com.perso.samatv.data.WatchEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Inet4Address
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit

/** What two devices exchange: everything one knows; the most recent change wins on each side. */
@Serializable
data class SyncPayload(
    val deviceId: String,
    val deviceName: String,
    val episodes: List<WatchEntry>,
    val favorites: List<FavoriteChange>,
    val maxHeight: Int,
    val maxHeightAt: Long,
    /** Shows removed from "Reprendre la lecture" (slug -> when). Absent from older app versions. */
    val resumeHidden: Map<String, Long> = emptyMap(),
)

/** A favorite added ([favorite] set) or removed ([favorite] null) at [updatedAt]. */
@Serializable
data class FavoriteChange(val slug: String, val favorite: FavoriteEntry? = null, val updatedAt: Long)

/** Another SamaTV on the Wi-Fi. [id] and [name] are known once it answered. */
@Serializable
data class Peer(
    val host: String,
    val port: Int,
    val id: String? = null,
    val name: String? = null,
    val lastSync: Long = 0,
    /** True when it answered but uses another sync code (not paired). */
    val otherCode: Boolean = false,
    val reachable: Boolean = true,
)

/**
 * Syncs watch progress, "Ma liste" and the preferred quality with the other SamaTV apps on the same
 * Wi-Fi, without any server:
 *  - each app runs a tiny HTTP server and announces it with mDNS (service "_samatv._tcp");
 *  - paired devices share a sync code: entering the TV's code on the phone pairs them;
 *  - a sync is one POST /sync each way: the caller sends everything it has, the other side merges
 *    it and answers with everything it has. Per item, the most recent change wins.
 * Syncing happens while both apps are open: on launch, every minute, and shortly after changes.
 */
class SyncManager(context: Context, private val library: LibraryStore) : LibraryStore.Listener {

    data class State(
        val code: String,
        val address: String?,
        val peers: List<Peer> = emptyList(),
        val syncing: Boolean = false,
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val playerPrefs = appContext.getSharedPreferences("player", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val server = LanServer(::handleRequest)
    private val nsd = appContext.getSystemService(NsdManager::class.java)
    private val syncMutex = Mutex()
    private val resolveMutex = Mutex()

    private val deviceId: String =
        prefs.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_DEVICE_ID, it).apply() }

    val deviceName: String =
        Settings.Global.getString(appContext.contentResolver, "device_name")?.ifBlank { null } ?: Build.MODEL

    val code: String
        get() = prefs.getString(KEY_CODE, null) ?: newCode().also { prefs.edit().putString(KEY_CODE, it).apply() }

    private val _state = MutableStateFlow(State(code, null, loadPeers()))
    val state: StateFlow<State> = _state.asStateFlow()

    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var loopJob: Job? = null
    private var pushJob: Job? = null

    fun start() {
        library.listener = this
        server.start(scope, PORT)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = onForeground()
            override fun onStop(owner: LifecycleOwner) = onBackground()
        })
    }

    /** Pairs with the device showing [input]. Returns a message for the user. */
    suspend fun join(input: String): Pair<Boolean, String> {
        val newCode = input.uppercase().filter { it in ALPHABET }
        if (newCode.length != CODE_LENGTH) return false to "Le code fait $CODE_LENGTH caractères (ex. ABCD-EFGH)"
        prefs.edit().putString(KEY_CODE, newCode).apply()
        _state.update { it.copy(code = newCode) }
        syncAll()
        val paired = _state.value.peers.filter { it.reachable && !it.otherCode && it.lastSync > 0 }
        return if (paired.isNotEmpty()) {
            true to "Associé à ${paired.joinToString { it.name ?: it.host }} : historique et Ma liste partagés."
        } else {
            true to "Code enregistré. L'autre appareil n'est pas encore visible : ouvrez SamaTV dessus, sur le même Wi-Fi."
        }
    }

    /** Adds a device by IP address, for networks where automatic discovery doesn't work. */
    suspend fun addByAddress(input: String): Pair<Boolean, String> {
        val host = input.trim().substringBefore(':')
        val port = input.trim().substringAfter(':', "").toIntOrNull() ?: PORT
        if (!IPV4.matches(host)) return false to "Adresse invalide (ex. 192.168.1.42)"
        addPeer(host, port)
        syncAll()
        val peer = _state.value.peers.firstOrNull { it.host == host }
        return when {
            peer == null || !peer.reachable -> false to "Aucun SamaTV ouvert à cette adresse."
            peer.otherCode -> false to "${peer.name ?: host} a un autre code : entrez son code ci-dessus."
            else -> true to "Associé à ${peer.name ?: host}."
        }
    }

    /** Syncs now (leaving the player, "Synchroniser maintenant"). */
    fun flush() {
        scope.launch { syncAll() }
    }

    fun onQualityChanged(maxHeight: Int) {
        playerPrefs.edit().putInt(KEY_MAX_HEIGHT, maxHeight).putLong(KEY_MAX_HEIGHT_AT, System.currentTimeMillis()).apply()
        schedulePush(SOON_MS)
    }

    override fun onEpisodeSaved(entry: WatchEntry) =
        schedulePush(if (entry.finished) SOON_MS else WHILE_WATCHING_MS)

    override fun onFavoriteChanged(slug: String, favorite: FavoriteEntry?, updatedAt: Long) = schedulePush(SOON_MS)

    override fun onResumeHiddenChanged() = schedulePush(SOON_MS)

    // ---------------------------------------------------------------- lifecycle

    private fun onForeground() {
        _state.update { it.copy(address = wifiAddress()) }
        advertise()
        discover()
        loopJob?.cancel()
        loopJob = scope.launch {
            while (true) {
                syncAll()
                delay(LOOP_MS)
            }
        }
    }

    private fun onBackground() {
        loopJob?.cancel()
        // One last push of what was just watched, then stop announcing ourselves.
        scope.launch { syncAll() }
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
    }

    private fun schedulePush(delayMs: Long) {
        if (pushJob?.isActive == true && delayMs >= WHILE_WATCHING_MS) return
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(delayMs)
            syncAll()
        }
    }

    // ---------------------------------------------------------------- client side

    private suspend fun syncAll() = syncMutex.withLock {
        _state.update { it.copy(address = wifiAddress()) }
        val peers = _state.value.peers
        if (peers.isEmpty()) return@withLock
        _state.update { it.copy(syncing = true) }
        for (peer in peers) syncWith(peer)
        _state.update { it.copy(syncing = false) }
    }

    private suspend fun syncWith(peer: Peer) {
        val body = json.encodeToString(localPayload())
        val request = Request.Builder()
            .url("http://${peer.host}:${peer.port}/sync")
            .header(HEADER_CODE, code)
            .post(body.toRequestBody(JSON_TYPE))
            .build()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(request).execute().use { response ->
                    response.code to response.body?.string().orEmpty()
                }
            }.getOrNull()
        }
        when {
            result == null -> updatePeer(peer.host, peer.port) { it.copy(reachable = false) }
            result.first == 403 -> {
                val info = runCatching { json.decodeFromString<PeerInfo>(result.second) }.getOrNull()
                updatePeer(peer.host, peer.port) { it.copy(reachable = true, otherCode = true, id = info?.deviceId ?: it.id, name = info?.deviceName ?: it.name) }
            }
            result.first == 200 -> {
                val remote = runCatching { json.decodeFromString<SyncPayload>(result.second) }.getOrNull() ?: return
                if (remote.deviceId == deviceId) {
                    // Our own announcement: never sync with ourselves.
                    removePeer(peer.host, peer.port)
                    return
                }
                apply(remote)
                updatePeer(peer.host, peer.port) {
                    it.copy(id = remote.deviceId, name = remote.deviceName, lastSync = System.currentTimeMillis(), otherCode = false, reachable = true)
                }
            }
            else -> updatePeer(peer.host, peer.port) { it.copy(reachable = false) }
        }
    }

    // ---------------------------------------------------------------- server side

    @Serializable
    private data class PeerInfo(val deviceId: String, val deviceName: String)

    private fun handleRequest(method: String, path: String, headers: Map<String, String>, body: String): Pair<Int, String> {
        if (method != "POST" || path != "/sync") return 404 to "{}"
        if (headers[HEADER_CODE.lowercase()] != code) {
            return 403 to json.encodeToString(PeerInfo(deviceId, deviceName))
        }
        val remote = runCatching { json.decodeFromString<SyncPayload>(body) }.getOrNull() ?: return 400 to "{}"
        // On the main thread, like every other change to the library.
        val answer = runBlocking(Dispatchers.Main) {
            if (remote.deviceId != deviceId) apply(remote)
            localPayload()
        }
        return 200 to json.encodeToString(answer)
    }

    // ---------------------------------------------------------------- data

    private fun localPayload() = SyncPayload(
        deviceId = deviceId,
        deviceName = deviceName,
        episodes = library.episodes.value,
        favorites = library.favoriteChanges().map { (slug, favorite, updatedAt) -> FavoriteChange(slug, favorite, updatedAt) },
        maxHeight = playerPrefs.getInt(KEY_MAX_HEIGHT, 0),
        maxHeightAt = playerPrefs.getLong(KEY_MAX_HEIGHT_AT, 0L),
        resumeHidden = library.resumeHidden.value,
    )

    private fun apply(remote: SyncPayload) {
        library.mergeRemoteEpisodes(remote.episodes)
        remote.favorites.forEach { library.mergeRemoteFavorite(it.slug, it.favorite, it.updatedAt) }
        library.mergeRemoteResumeHidden(remote.resumeHidden)
        if (remote.maxHeightAt > playerPrefs.getLong(KEY_MAX_HEIGHT_AT, 0L)) {
            playerPrefs.edit().putInt(KEY_MAX_HEIGHT, remote.maxHeight).putLong(KEY_MAX_HEIGHT_AT, remote.maxHeightAt).apply()
        }
    }

    private fun addPeer(host: String, port: Int) {
        if (_state.value.peers.any { it.host == host && it.port == port }) return
        _state.update { it.copy(peers = it.peers + Peer(host, port)) }
        savePeers()
    }

    private fun updatePeer(host: String, port: Int, change: (Peer) -> Peer) {
        _state.update { state ->
            // The same device may come back with a new address: keep one entry per device id.
            val updated = state.peers.map { if (it.host == host && it.port == port) change(it) else it }
            val id = updated.firstOrNull { it.host == host && it.port == port }?.id
            state.copy(peers = updated.filterNot { id != null && it.id == id && (it.host != host || it.port != port) })
        }
        savePeers()
    }

    private fun removePeer(host: String, port: Int) {
        _state.update { state -> state.copy(peers = state.peers.filterNot { it.host == host && it.port == port }) }
        savePeers()
    }

    private fun loadPeers(): List<Peer> =
        prefs.getString(KEY_PEERS, null)?.let { runCatching { json.decodeFromString<List<Peer>>(it) }.getOrNull() }.orEmpty()

    private fun savePeers() {
        prefs.edit().putString(KEY_PEERS, json.encodeToString(_state.value.peers)).apply()
    }

    // ---------------------------------------------------------------- mDNS

    private fun advertise() {
        if (registration != null || server.port == 0) return
        val info = NsdServiceInfo().apply {
            serviceName = "SamaTV-$deviceName"
            serviceType = SERVICE_TYPE
            port = server.port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                registration = null
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        registration = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { registration = null }
    }

    private fun discover() {
        if (discovery != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                discovery = null
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                scope.launch { resolve(info) }
            }
        }
        discovery = listener
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { discovery = null }
    }

    /** Android resolves one service at a time. */
    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo) = resolveMutex.withLock {
        val resolved = kotlinx.coroutines.suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
            val listener = object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    if (cont.isActive) cont.resumeWith(Result.success(null))
                }
                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (cont.isActive) cont.resumeWith(Result.success(info))
                }
            }
            runCatching { nsd.resolveService(info, listener) }.onFailure { if (cont.isActive) cont.resumeWith(Result.success(null)) }
        } ?: return@withLock
        val host = (resolved.host as? Inet4Address)?.hostAddress ?: resolved.host?.hostAddress ?: return@withLock
        if (host == _state.value.address && resolved.port == server.port) return@withLock
        addPeer(host, resolved.port)
        syncAll()
    }

    /** IPv4 address on the Wi-Fi (or Ethernet, for TVs), or null when not on a local network. */
    @Suppress("DEPRECATION")
    private fun wifiAddress(): String? = runCatching {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        val local = connectivity.allNetworks.firstOrNull { network ->
            connectivity.getNetworkCapabilities(network)?.let {
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            } == true
        } ?: return@runCatching null
        connectivity.getLinkProperties(local)
            ?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    }.getOrNull()

    private companion object {
        const val SERVICE_TYPE = "_samatv._tcp"
        const val PORT = 47630
        const val HEADER_CODE = "X-Sama-Code"
        const val KEY_CODE = "code"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_PEERS = "peers"
        const val KEY_MAX_HEIGHT = "max_height"
        const val KEY_MAX_HEIGHT_AT = "max_height_at"
        const val CODE_LENGTH = 8
        const val LOOP_MS = 60_000L
        const val SOON_MS = 2_000L
        const val WHILE_WATCHING_MS = 30_000L
        /** No 0/O or 1/I: easy to read on a TV and type on a phone. */
        const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        fun newCode(): String {
            val random = SecureRandom()
            return String(CharArray(CODE_LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })
        }
    }
}
