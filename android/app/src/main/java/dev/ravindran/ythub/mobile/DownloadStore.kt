package dev.ravindran.ythub.mobile

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.ffmpeg.FFmpeg
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class YTHubApplication : Application() {
    override fun onCreate() { super.onCreate(); DownloadStore.init(this); MusicRepository.init(this); MusicPlayback.init(this); CloudAccount.init(this); CloudBackupPolicy.init(this); HertixAlerts.schedule(this) }
}

object DownloadStore {
    private lateinit var context: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val engineMutex = Mutex()
    private val active = mutableSetOf<String>()
    private val gson = Gson()
    private val _prefs = MutableStateFlow(Preferences())
    val prefs = _prefs.asStateFlow()
    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items = _items.asStateFlow()
    private val _engine = MutableStateFlow("Checking local media engine…")
    val engine = _engine.asStateFlow()
    private val _sharedUrl = MutableStateFlow("")
    val sharedUrl = _sharedUrl.asStateFlow()
    @Volatile private var ready = false
    @Volatile private var runtimeVersion = ""
    private var updatingEngine = false
    private var preparingQueue = false
    private val enginePrefs get() = context.getSharedPreferences("ythub-engine", Context.MODE_PRIVATE)
    private val historyFile get() = File(context.filesDir, "downloads.json")
    val workRoot get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "media").apply { mkdirs() }
    fun init(ctx: Context) {
        context = ctx.applicationContext
        val stored = context.getSharedPreferences("ythub", Context.MODE_PRIVATE).getString("settings", null)
        _prefs.value = runCatching { gson.fromJson(stored, Preferences::class.java) }.getOrNull() ?: Preferences()
        val loaded = runCatching {
            gson.fromJson<List<DownloadItem>>(historyFile.readText(), object : TypeToken<List<DownloadItem>>() {}.type)
        }.onFailure {
            // Keep an unreadable history: the next save would otherwise replace it with an empty list.
            if (historyFile.isFile && historyFile.length() > 0) runCatching { historyFile.copyTo(File(historyFile.path + ".corrupt-" + System.currentTimeMillis())) }
        }.getOrNull().orEmpty()
        val recovered = DownloadRecoveryRules.recoverOnStartup(loaded)
        _items.value = recovered
        if (recovered != loaded) runCatching { persist() }
        scheduleRecoveryIfNeeded()
        scope.launch {
            initializeEngine()
            if (hasWork()) schedule()
        }
    }
    internal suspend fun awaitEngineAndStartQueue() {
        initializeEngine()
        if (ready && hasWork()) schedule()
    }
    fun scheduleRecoveryIfNeeded() {
        if (!::context.isInitialized) return
        val itemsSnapshot = synchronized(lock) { _items.value }
        val hasWork = DownloadRecoveryRules.hasRecoverableWork(itemsSnapshot)
        val requireWifi = prefs.value.wifiOnly || (cloudWifiOnly && itemsSnapshot.any { it.cloudRecord != null && !it.terminal })
        DownloadRecoveryJob.syncSchedule(context, hasWork, requireWifi)
    }
    fun share(url: String) { _sharedUrl.value = url }
    fun consumeShare() { _sharedUrl.value = "" }
    fun savePrefs(value: Preferences) {
        _prefs.value = value.copy(concurrency = value.concurrency.coerceIn(1, 3), retries = value.retries.coerceIn(0, 10))
        context.getSharedPreferences("ythub", Context.MODE_PRIVATE).edit().putString("settings", gson.toJson(_prefs.value)).apply()
        schedule()
        scheduleRecoveryIfNeeded()
        HertixAlerts.schedule(context)
    }
    private fun persist() {
        val temporary = File(context.filesDir, "downloads.json.tmp")
        temporary.outputStream().use { stream -> stream.write(gson.toJson(_items.value).toByteArray()); stream.fd.sync() }
        check(temporary.renameTo(historyFile)) { "Could not save download history" }
    }
    private fun change(id: String, save: Boolean = true, operation: (DownloadItem) -> DownloadItem) {
        synchronized(lock) {
            _items.value = _items.value.map { if (it.id == id) operation(it) else it }
            if (save) persist()
        }
    }
    private suspend fun initializeEngine() = engineMutex.withLock {
        if (ready) return@withLock
        try {
            YoutubeDL.getInstance().init(context)
            FFmpeg.getInstance().init(context)
            runtimeVersion = YoutubeDL.getInstance().execute(YoutubeDLRequest(emptyList<String>()).addOption("--version")).out.trim().removePrefix("yt-dlp ")
            ready = true
            _engine.value = "Local media engine ready"
        } catch (e: Exception) { _engine.value = "Engine unavailable: ${e.message}" }
    }
    suspend fun updateEngine(force: Boolean = true): String = withContext(Dispatchers.IO) {
        initializeEngine()
        check(ready) { _engine.value }
        engineMutex.withLock {
            if (!force && !engineCheckDue()) return@withLock "yt-dlp ${engineVersion()}"
            synchronized(lock) {
                check(active.isEmpty() && !updatingEngine) { "Wait for active downloads before updating the engine." }
                updatingEngine = true
            }
            try {
                _engine.value = "Updating local media engine…"
                YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
                runtimeVersion = YoutubeDL.getInstance().execute(YoutubeDLRequest(emptyList<String>()).addOption("--version")).out.trim().removePrefix("yt-dlp ")
                "yt-dlp $runtimeVersion"
            } finally {
                // Back off failed network checks too; a queue must not get stuck retrying an update.
                enginePrefs.edit().putLong("last_check", System.currentTimeMillis()).apply()
                synchronized(lock) { updatingEngine = false }
                _engine.value = "Local media engine ready"
                schedule()
            }
        }
    }
    fun engineVersion() = runtimeVersion.ifBlank { "Checking installed version…" }
    private fun engineCheckDue() = engineUpdateDue(System.currentTimeMillis(), enginePrefs.getLong("last_check", 0))
    private suspend fun refreshEngineIfDue() {
        if (!engineCheckDue()) return
        try { updateEngine(force = false) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the installed engine usable when the update service is offline. */ }
    }
    private fun request(url: String, options: Preferences): YoutubeDLRequest {
        val request = YoutubeDLRequest(url).addOption("--ignore-config")
            .addOption("--socket-timeout", 30)
            .addOption("--retries", options.retries.coerceAtLeast(5))
            .addOption("--fragment-retries", 10)
            .addOption("--extractor-retries", 5)
            .addOption("--file-access-retries", 5)
            .addOption("--retry-sleep", "fragment:exp=1:20")
        if (options.proxy.isNotBlank()) request.addOption("--proxy", options.proxy)
        if (options.cookiesPath.isNotBlank()) request.addOption("--cookies", options.cookiesPath)
        return request
    }
    suspend fun analyze(raw: String, playlist: Boolean): MediaInfo = withContext(Dispatchers.IO) {
        val url = validYouTubeUrl(raw)
        initializeEngine()
        check(ready) { _engine.value }
        if (synchronized(lock) { active.isEmpty() && !preparingQueue }) refreshEngineIfDue()
        val request = request(url, prefs.value).addOption("--dump-single-json").addOption("--skip-download")
        if (playlist) request.addOption("--flat-playlist") else request.addOption("--no-playlist")
        val result = YoutubeDL.getInstance().execute(request, "analysis-${UUID.randomUUID()}")
        parseMedia(JSONObject(result.out.trim()), url)
    }

    /** Resolves a direct video+audio stream URL for in-app preview playback before downloading. */
    internal suspend fun resolvePreviewStream(raw: String): PreviewStreamInfo = withContext(Dispatchers.IO) {
        val url = validYouTubeUrl(raw)
        initializeEngine()
        check(ready) { _engine.value }
        val request = request(url, prefs.value)
            .addOption("--dump-single-json")
            .addOption("--skip-download")
            .addOption("--no-playlist")
            .addOption("-f", "best[ext=mp4][acodec!=none][vcodec!=none]/best[acodec!=none][vcodec!=none]/bestvideo[ext=mp4][height<=720]+bestaudio[ext=m4a]/best")
        val result = YoutubeDL.getInstance().execute(request, "preview-${UUID.randomUUID()}")
        val json = JSONObject(result.out.trim())
        val requested = json.optJSONArray("requested_formats")
        var videoUrl = ""
        var audioUrl = ""
        var width = json.optInt("width", 0)
        var height = json.optInt("height", 0)
        val headers = linkedMapOf<String, String>()
        fun collectHeaders(obj: JSONObject?) {
            val h = obj?.optJSONObject("http_headers") ?: return
            val keys = h.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = h.optString(key)
                if (value.isNotBlank()) headers[key] = value
            }
        }
        val directUrl = json.optString("url").takeIf { it.startsWith("http") }.orEmpty()
        if (directUrl.isNotBlank() && requested == null) {
            videoUrl = directUrl
            collectHeaders(json)
        } else if (requested != null && requested.length() > 0) {
            for (i in 0 until requested.length()) {
                val fmt = requested.optJSONObject(i) ?: continue
                val fmtUrl = fmt.optString("url").takeIf { it.startsWith("http") } ?: continue
                val vcodec = fmt.optString("vcodec", "none")
                val acodec = fmt.optString("acodec", "none")
                if (videoUrl.isBlank() && vcodec != "none") {
                    videoUrl = fmtUrl
                    if (width <= 0) width = fmt.optInt("width", 0)
                    if (height <= 0) height = fmt.optInt("height", 0)
                    collectHeaders(fmt)
                } else if (audioUrl.isBlank() && acodec != "none") {
                    audioUrl = fmtUrl
                    if (headers.isEmpty()) collectHeaders(fmt)
                }
            }
        }
        if (videoUrl.isBlank()) {
            val formats = json.optJSONArray("formats")
            if (formats != null) {
                val muxed = (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
                    .filter { fmt ->
                        fmt.optString("url").startsWith("http") &&
                            fmt.optString("vcodec", "none") != "none" &&
                            fmt.optString("acodec", "none") != "none"
                    }
                    .sortedByDescending { it.optInt("height", 0) }
                val chosen = muxed.firstOrNull { it.optString("ext") == "mp4" && it.optInt("height", 0) <= 720 }
                    ?: muxed.firstOrNull()
                if (chosen != null) {
                    videoUrl = chosen.optString("url")
                    width = chosen.optInt("width", width)
                    height = chosen.optInt("height", height)
                    collectHeaders(chosen)
                }
            }
        }
        check(videoUrl.isNotBlank()) { "Preview stream is unavailable for this video. You can open it on YouTube or download directly." }
        val thumbs = json.optJSONArray("thumbnails")
        val thumb = json.optString("thumbnail").ifBlank {
            thumbs?.optJSONObject((thumbs.length() - 1).coerceAtLeast(0))?.optString("url").orEmpty()
        }
        PreviewStreamInfo(
            videoUrl = videoUrl,
            audioUrl = audioUrl,
            title = json.optString("title"),
            channel = json.optString("uploader").ifBlank { json.optString("channel") },
            thumbnail = highResYouTubeThumb(thumb, 720),
            durationSeconds = json.optLong("duration", 0),
            views = json.optLong("view_count", 0),
            width = width,
            height = height,
            headers = headers
        )
    }
    private fun parseMedia(json: JSONObject, source: String): MediaInfo {
        val entries = json.optJSONArray("entries")
        val children = if (entries != null) (0 until entries.length()).mapNotNull { index ->
            val entry = entries.optJSONObject(index) ?: return@mapNotNull null
            val id = entry.optString("id")
            val url = entry.optString("webpage_url").ifBlank { entry.optString("url") }.let { if (it.startsWith("https://")) it else "https://www.youtube.com/watch?v=$id" }
            parseMedia(entry, url)
        } else emptyList()
        val formats = json.optJSONArray("formats")
        val heights = if (formats == null) emptyList() else (0 until formats.length()).mapNotNull { formats.optJSONObject(it)?.optInt("height")?.takeIf { h -> h > 0 } }.distinct().sortedDescending()
        val thumbnails = json.optJSONArray("thumbnails")
        val thumbnail = json.optString("thumbnail").ifBlank { thumbnails?.optJSONObject((thumbnails.length() - 1).coerceAtLeast(0))?.optString("url") ?: children.firstOrNull()?.thumbnail.orEmpty() }
        return MediaInfo(source, json.optString("title", "YouTube media"), json.optString("uploader").ifBlank { json.optString("channel") }, thumbnail,
            json.optLong("duration", 0), json.optLong("view_count", 0), json.optString("upload_date"), entries != null, children, heights,
            if (entries != null) json.optInt("playlist_count", children.size).coerceAtLeast(children.size) else 1)
    }
    fun latestForUrl(url: String): DownloadItem? {
        val key = normalizeYouTubeKey(url)
        return _items.value.firstOrNull { normalizeYouTubeKey(it.media.url) == key }
    }
    fun activeForUrl(url: String): DownloadItem? {
        val key = normalizeYouTubeKey(url)
        return _items.value.firstOrNull { !it.terminal && normalizeYouTubeKey(it.media.url) == key }
    }
    suspend fun enqueueWhenReady(media: MediaInfo, audio: Boolean, quality: String, createLibraryPlaylist: Boolean? = null, libraryPlaylistName: String? = null): String {
        initializeEngine()
        return enqueue(media, audio, quality, createLibraryPlaylist, libraryPlaylistName)
    }
    fun enqueueMultiple(medias: List<MediaInfo>, audio: Boolean, quality: String): List<String> {
        require(medias.isNotEmpty()) { "Select at least one track to download." }
        check(ready) { _engine.value }
        val ids = mutableListOf<String>()
        synchronized(lock) {
            val pendingCount = _items.value.count { !it.terminal }
            val available = (100 - pendingCount).coerceAtLeast(0)
            require(available > 0) { "Queue is full. Complete or remove an existing task first." }
            val newItems = mutableListOf<DownloadItem>()
            for (media in medias) {
                val existing = _items.value.firstOrNull { !it.terminal && normalizeYouTubeKey(it.media.url) == normalizeYouTubeKey(media.url) }
                if (existing != null) { ids += existing.id; continue }
                if (newItems.size >= available) break
                val id = UUID.randomUUID().toString()
                newItems += DownloadItem(id, media, audio, quality, state = if (prefs.value.autoStart) "Queued" else "Paused", options = prefs.value)
                ids += id
            }
            if (newItems.isNotEmpty()) {
                _items.value = newItems.reversed() + _items.value
                persist()
            }
        }
        ensureService()
        scheduleRecoveryIfNeeded()
        return ids
    }
    fun enqueue(media: MediaInfo, audio: Boolean, quality: String, createLibraryPlaylist: Boolean? = null, libraryPlaylistName: String? = null): String {
        require(createLibraryPlaylist != true || (audio && media.playlist && !libraryPlaylistName.isNullOrBlank())) { "Enter a name for the audio playlist" }
        check(ready) { _engine.value }
        val key = normalizeYouTubeKey(media.url)
        val id = UUID.randomUUID().toString()
        val item = DownloadItem(id, media, audio, quality, state = if (prefs.value.autoStart) "Queued" else "Paused", options = prefs.value, createLibraryPlaylist = createLibraryPlaylist, libraryPlaylistName = libraryPlaylistName?.trim())
        synchronized(lock) {
            val existing = _items.value.firstOrNull { !it.terminal && normalizeYouTubeKey(it.media.url) == key && it.audio == audio }
            if (existing != null) {
                ensureService()
                return existing.id
            }
            require(_items.value.count { !it.terminal } < 100) { "Queue is full. Complete or remove an existing task first." }
            _items.value = listOf(item) + _items.value
            persist()
        }
        ensureService()
        scheduleRecoveryIfNeeded()
        return id
    }
    private fun ensureService() {
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }
    fun enqueueCloud(record: com.google.gson.JsonObject, play: Boolean): String {
        val owner=CloudAccount.state.value.userId ?: error("Sign in first")
        val objectId=record.get("id").asString
        val id="cloud-$owner-$objectId"
        synchronized(lock) {
            val existing=_items.value.find {it.id==id}
            if(existing!=null && !existing.terminal) return id
            val item=DownloadItem(id,MediaInfo("cloud://$objectId",record.get("display_name").asString),true,"original",cloudRecord=record.toString(),accountId=owner,playWhenReady=play,options=prefs.value)
            _items.value=_items.value.filterNot {it.id==id}+item;persist()
        }
        ensureService();schedule();scheduleRecoveryIfNeeded();return id
    }
    var cloudExternalStorage: Boolean
        get()=context.getSharedPreferences("cloud-download-prefs",0).getBoolean("externalStorage",false)
        set(value){context.getSharedPreferences("cloud-download-prefs",0).edit().putBoolean("externalStorage",value).apply()}
    var cloudStorageReserveMb: Int
        get()=context.getSharedPreferences("cloud-download-prefs",0).getInt("storageReserve",64).coerceIn(16,512)
        set(value){context.getSharedPreferences("cloud-download-prefs",0).edit().putInt("storageReserve",value.coerceIn(16,512)).apply()}
    var cloudWifiOnly: Boolean
        get()=context.getSharedPreferences("cloud-download-prefs",0).getBoolean("wifiOnly",false)
        set(value){context.getSharedPreferences("cloud-download-prefs",0).edit().putBoolean("wifiOnly",value).apply();schedule()}
    var cloudConcurrency: Int
        get()=context.getSharedPreferences("cloud-download-prefs",0).getInt("concurrency",1).coerceIn(1,3)
        set(value){context.getSharedPreferences("cloud-download-prefs",0).edit().putInt("concurrency",value.coerceIn(1,3)).apply();schedule()}
    private fun cloudNetworkAllowed():Boolean {
        if(!cloudWifiOnly)return true
        val manager=context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)==true
    }
    var cloudAutoRetry: Boolean
        get()=context.getSharedPreferences("cloud-download-prefs",0).getBoolean("autoRetry",true)
        set(value){context.getSharedPreferences("cloud-download-prefs",0).edit().putBoolean("autoRetry",value).apply()}
    fun startQueue() { schedule() }
    private fun schedule() {
        if (!ready) return
        synchronized(lock) {
            if (updatingEngine || preparingQueue) return
            if (active.isEmpty() && _items.value.any { it.state == "Queued" } && engineCheckDue()) {
                preparingQueue = true
                scope.launch {
                    try { refreshEngineIfDue() }
                    finally {
                        synchronized(lock) { preparingQueue = false }
                        schedule()
                    }
                }
                return
            }
            for (item in _items.value.asReversed()) {
                if (active.size >= prefs.value.concurrency) break
                if (item.state != "Queued" || item.id in active) continue
                if (prefs.value.wifiOnly && !isUnmeteredNetwork()) {
                    scheduleRecoveryIfNeeded()
                    continue
                }
                if(item.cloudRecord!=null && item.retryAfter>System.currentTimeMillis()) {scope.launch {delay((item.retryAfter-System.currentTimeMillis()).coerceAtLeast(1));schedule()};continue}
                if(item.cloudRecord!=null && (!cloudNetworkAllowed() || _items.value.count {it.id in active && it.cloudRecord!=null}>=cloudConcurrency)) {
                    scope.launch {delay(15000);schedule()};continue
                }
                active.add(item.id)
                change(item.id) { it.copy(state = "Downloading", line = "Connecting to YouTube…") }
                scope.launch {
                    try {
                        if(item.cloudRecord!=null) {
                            try {
                                check(CloudAccount.state.value.userId==item.accountId) { "Sign in to the task's account to retry" }
                                CloudMedia.performDownload(context,com.google.gson.JsonParser.parseString(item.cloudRecord).asJsonObject,item.playWhenReady) { percent ->
                                    checkRunning(item.id)
                                    change(item.id,save=false) {it.copy(progress=percent.toFloat(),line="Downloading cloud audio")}
                                }
                                change(item.id) {if(it.state in listOf("Paused","Cancelled")) it else it.copy(state="Completed",progress=100f,line="Verified and added to library")}
                            } catch(e: Exception) {
                                if(e !is CancellationException) {
                                    val transient=e is java.io.IOException && (e !is CloudHttpException || e.status==429 || e.status>=500)
                                    val retry=transient && cloudAutoRetry && item.cloudAttempts<item.options.retries
                                    val wait=cloudRetryDelay(item.cloudAttempts)
                                    change(item.id) {it.copy(state=if(retry) "Queued" else "Failed",cloudAttempts=it.cloudAttempts+1,retryAfter=if(retry)System.currentTimeMillis()+wait else 0,error="Cloud transfer failed",line=if(retry) "Waiting to retry" else "Cloud download failed · retry available")}
                                    if(retry)scope.launch {delay(wait);schedule()}
                                }
                            }
                        } else perform(item)
                    } finally {
                        synchronized(lock) { active.remove(item.id) }
                        schedule()
                    }
                }
            }
        }
    }
    private fun isUnmeteredNetwork(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }
    fun hasWork(): Boolean = synchronized(lock) { active.isNotEmpty() || _items.value.any { it.state == "Queued" } }
    fun pause(id: String) {
        change(id) { if (it.terminal || it.state == "Paused") it else it.copy(state = "Paused", line = "Paused · resume to continue") }
        scope.launch { YoutubeDL.getInstance().destroyProcessById(id) }
        scheduleRecoveryIfNeeded()
    }
    fun cancel(id: String) {
        change(id) { if (it.terminal) it else it.copy(state = "Cancelled", line = "Download cancelled") }
        scope.launch { YoutubeDL.getInstance().destroyProcessById(id) }
        scheduleRecoveryIfNeeded()
    }
    fun resume(id: String) {
        synchronized(lock) { require(id !in active) { "The previous worker is stopping. Try again in a moment." } }
        change(id) {
            if (it.state in listOf("Paused", "Interrupted", "Failed", "Cancelled")) {
                val failedCount = it.failedEntryIds.orEmpty().size
                val failedOnly = it.media.playlist && failedCount > 0
                it.copy(state = "Queued", error = "", line = if (failedOnly) "Retrying $failedCount failed tracks" else "Resuming unfinished tracks")
            } else it
        }
        ensureService()
        scheduleRecoveryIfNeeded()
    }
    fun remove(id: String) {
        synchronized(lock) {
            require(id !in active) { "Stop this download before removing it." }
            _items.value = _items.value.filterNot { it.id == id }; persist()
        }
        scheduleRecoveryIfNeeded()
    }
    fun deleteLocalCopy(id: String) {
        val item = synchronized(lock) {
            _items.value.firstOrNull { it.id == id } ?: error("Download history entry was not found.")
        }
        require(item.terminal) { "Stop this download before deleting files from storage." }
        val uris = (item.uris + listOfNotNull(item.zipUri.takeIf { it.isNotBlank() })).distinct()
        require(uris.isNotEmpty()) { "This download has no local files to delete." }
        val remaining = mutableSetOf<String>()
        uris.forEach { raw ->
            try {
                val uri = Uri.parse(raw)
                require(uri.scheme == "content" && uri.authority == "media" && "downloads" in uri.pathSegments) {
                    "This item is not a Hertix Downloads file."
                }
                val deleted = context.contentResolver.delete(uri, null, null)
                if (deleted == 0) {
                    val stillExists = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false }.getOrDefault(false)
                    if (stillExists) remaining += raw
                }
            } catch (_: Exception) { remaining += raw }
        }
        synchronized(lock) {
            val current = _items.value.firstOrNull { it.id == id } ?: error("Download history entry was not found.")
            val keptUris = current.uris.filter { it in remaining }
            val keptZip = current.zipUri.takeIf { it in remaining }.orEmpty()
            _items.value = _items.value.map { candidate ->
                if (candidate.id == id) candidate.copy(
                    uris = keptUris,
                    zipUri = keptZip,
                    localCopyDeleted = remaining.isEmpty(),
                    bytes = if (remaining.isEmpty()) 0L else candidate.bytes,
                    line = if (remaining.isEmpty()) "Local copy deleted" else "Some local files could not be deleted",
                    error = if (remaining.isEmpty()) "" else "Retry deleting the remaining local files."
                ) else candidate
            }
            persist()
        }
        check(remaining.isEmpty()) { "Some local files could not be deleted. Try again." }
    }
    private fun current(id: String) = _items.value.first { it.id == id }
    private fun checkRunning(id: String) { if (current(id).state in listOf("Paused", "Cancelled")) throw CancellationException() }
    private suspend fun perform(item: DownloadItem) {
        val directory = File(workRoot, item.id).apply { mkdirs() }
        try {
            checkRunning(item.id)
            DownloadRecoveryRules.preparePartialDirectory(directory)
            val allSources = if (item.media.playlist) item.media.entries else listOf(item.media)
            check(allSources.isNotEmpty()) { "This playlist has no downloadable items." }
            val alreadySaved = directory.listFiles().orEmpty().filter { it.isFile && it.length() > 0 }.map { it.name }
            val completedIds = current(item.id).completedEntryIds.orEmpty().toMutableSet()
            completedIds += allSources.map(::playlistEntryKey).filter { key -> alreadySaved.any { it.contains("[$key].") } }
            val failedIds = current(item.id).failedEntryIds.orEmpty().toMutableSet()
            if (item.media.playlist && failedIds.isEmpty() && current(item.id).failedCount > 0) {
                failedIds += allSources.map(::playlistEntryKey).filterNot { it in completedIds }
            }
            failedIds -= completedIds
            if (item.media.playlist) change(item.id) {
                it.copy(completedEntryIds = completedIds.toList(), failedEntryIds = failedIds.toList(),
                    completedCount = completedIds.size, failedCount = failedIds.size)
            }
            val pendingSources = allSources.withIndex().filter { (_, media) ->
                val key = playlistEntryKey(media)
                key !in completedIds && (failedIds.isEmpty() || key in failedIds)
            }
            val sourceFiles = current(item.id).playlistFileOrder.orEmpty().toMutableList()
            if (item.media.playlist && failedIds.isNotEmpty()) {
                change(item.id) { it.copy(line = "Retrying failed tracks · ${completedIds.size}/${allSources.size} already complete") }
            }
            for ((attemptIndex, indexedMedia) in pendingSources.withIndex()) {
                val index = indexedMedia.index
                val media = indexedMedia.value
                val entryKey = playlistEntryKey(media)
                checkRunning(item.id)
                check(directory.usableSpace > 256L * 1024 * 1024) { "Storage almost full. Free at least 256 MB, then retry." }
                val prefix = if (item.media.playlist && item.options.preserveOrder) "%03d - ".format(index + 1) else ""
                val request = request(media.url, item.options).addOption("--no-playlist").addOption("--newline")
                    .addOption("--continue").addOption("--no-mtime").addOption("--restrict-filenames")
                    // Parallel fragment fetching improves adaptive-stream downloads; HTTP chunks
                    // help providers that throttle long single-stream responses. yt-dlp safely
                    // falls back for extractors that do not support either transport strategy.
                    .addOption("--concurrent-fragments", 4).addOption("--http-chunk-size", "10M")
                    .addOption("-o", File(directory, "$prefix%(title).120B [%(id)s].%(ext)s").absolutePath)
                if (item.audio) {
                    request.addOption("-f", "bestaudio/best").addOption("--extract-audio").addOption("--audio-format", "mp3")
                        .addOption("--audio-quality", if (item.quality == "best") "0" else "${item.quality}K")
                        .addOption("--embed-metadata").addOption("--embed-thumbnail").addOption("--convert-thumbnails", "jpg")
                } else {
                    val limit = if (item.quality == "best") "" else "[height<=${item.quality.toInt()}]"
                    request.addOption("-f", "bestvideo$limit[ext=mp4]+bestaudio[ext=m4a]/best$limit[ext=mp4]/best$limit")
                        .addOption("--merge-output-format", "mp4")
                }
                if (item.audio && item.media.playlist) request.addOption("--print", "after_move:__YTHUB_FILE__%(filepath)s").addOption("--no-simulate").addOption("--no-quiet")
                var lastUpdate = 0L
                try {
                    val result = YoutubeDL.getInstance().execute(request, item.id) { progress, eta, line ->
                        val time = System.currentTimeMillis()
                        if (time - lastUpdate > 250) {
                            lastUpdate = time
                            change(item.id, false) {
                                if (it.state in listOf("Paused", "Cancelled")) it else it.copy(
                                    state = if (line.contains("[ExtractAudio]") || line.contains("[Merger]")) "Processing" else "Downloading",
                                    progress = ((completedIds.size + attemptIndex + progress.coerceIn(0f, 100f) / 100f) / allSources.size) * 100f,
                                    eta = eta, line = if (allSources.size > 1) "${completedIds.size + attemptIndex + 1}/${allSources.size} · ${line.takeLast(180)}" else line.takeLast(180))
                            }
                        }
                    }
                    if (item.audio && item.media.playlist) {
                        val path = result.out.lineSequence().lastOrNull { it.startsWith("__YTHUB_FILE__") }?.removePrefix("__YTHUB_FILE__")?.trim()
                        val saved = path?.let { File(it).canonicalFile }
                        check(saved != null && saved.parentFile == directory.canonicalFile && saved.isFile) { "Could not identify the downloaded song. Retry to finish importing the playlist." }
                        if (saved.name !in sourceFiles) sourceFiles.add(saved.name)
                        change(item.id) { it.copy(playlistFileOrder = sourceFiles.toList()) }
                    }
                    if (item.media.playlist) {
                        completedIds += entryKey
                        failedIds -= entryKey
                    }
                } catch (e: Exception) {
                    checkRunning(item.id)
                    val msg = e.message.orEmpty()
                    if (msg.contains("416") || msg.contains("Range", ignoreCase = true) || msg.contains("unable to resume", ignoreCase = true)) {
                        DownloadRecoveryRules.clearCorruptPartials(directory)
                    }
                    if (!item.media.playlist) throw e
                    failedIds += entryKey
                }
                change(item.id) {
                    if (it.state in listOf("Paused", "Cancelled")) it else it.copy(
                        completedEntryIds = completedIds.toList(), failedEntryIds = failedIds.toList(),
                        completedCount = if (it.media.playlist) completedIds.size else 0,
                        failedCount = failedIds.size,
                        line = if (it.media.playlist) "${completedIds.size}/${allSources.size} complete · ${failedIds.size} failed" else it.line
                    )
                }
            }
            val latest = current(item.id)
            val completed = if (item.media.playlist) latest.completedEntryIds.orEmpty().size else if (pendingSources.isNotEmpty()) 1 else 0
            val failures = if (item.media.playlist) latest.failedEntryIds.orEmpty().size else 0
            checkRunning(item.id)
            val files = directory.listFiles()?.filter { DownloadRecoveryRules.validateOutputFile(it) }?.sortedBy { it.name } ?: emptyList()
            check(files.isNotEmpty()) { "No media was downloaded. Retry or update the engine in Settings." }
            var zipUri = ""
            if (item.media.playlist && item.options.autoZip) {
                change(item.id) { if (it.state in listOf("Paused", "Cancelled")) it else it.copy(state = "Zipping", line = "Creating playlist ZIP…") }
                val zip = File(directory, "${safeName(item.media.title)}.zip")
                val part = File(directory, "playlist.zip.part")
                ZipOutputStream(part.outputStream().buffered()).use { output ->
                    for (file in files) {
                        checkRunning(item.id)
                        output.putNextEntry(ZipEntry(file.name))
                        file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { checkRunning(item.id); val read = input.read(buffer); if (read < 0) break; output.write(buffer, 0, read) } }
                        output.closeEntry()
                    }
                }
                check(part.renameTo(zip)) { "Unable to finalize ZIP" }
                zipUri = current(item.id).zipUri.ifBlank { export(zip, "application/zip", item) }
                change(item.id) { it.copy(zipUri = zipUri) }
            }
            checkRunning(item.id)
            change(item.id) { if (it.state in listOf("Paused", "Cancelled")) it else it.copy(state = "Exporting", line = "Saving to ${item.options.folderName}…") }
            val uris = current(item.id).uris.toMutableList()
            val exportedNames = current(item.id).exportedNames.toMutableList()
            if (item.exportsIndividualFiles(MusicRepository.state.value.settings.downloadPlaylists)) {
                for (file in files.filter { it.name !in exportedNames }) {
                    checkRunning(item.id)
                    uris.add(export(file, if (item.audio) "audio/mpeg" else "video/mp4", item))
                    exportedNames.add(file.name)
                    change(item.id) { it.copy(uris = uris.toList(), exportedNames = exportedNames.toList()) }
                }
            }
            checkRunning(item.id)
            change(item.id) { if (it.state in listOf("Paused", "Cancelled")) it else it.copy(state = if (failures == 0) "Completed" else "Failed", progress = 100f, bytes = files.sumOf { file -> file.length() },
                uris = uris.toList(), zipUri = zipUri.ifBlank { it.zipUri }, mime = if (item.audio) "audio/mpeg" else "video/mp4",
                line = "$completed downloaded${if (failures > 0) " · $failures failed" else " · saved to ${item.options.folderName}"}",
                error = if (failures > 0) "$failures playlist tracks failed. Retry failed tracks to download only the unfinished items." else "") }
            if (failures == 0) { directory.deleteRecursively(); DownloadService.notifyFinished(context, current(item.id)) } else DownloadService.notifyFailed(context, current(item.id))
            scheduleRecoveryIfNeeded()
            if (item.audio && (MusicRepository.state.value.settings.autoAdd || MusicRepository.state.value.settings.autoPlayDownload || item.createsLibraryPlaylist(MusicRepository.state.value.settings.downloadPlaylists))) {
                    MusicRepository.rescan(MusicRepository.state.value.settings.autoPlayDownload)
                    if (MusicRepository.state.value.settings.autoPlayDownload) withContext(Dispatchers.Main) {
                        val ids = current(item.id).orderedAudioUris().mapNotNull { uri -> MusicRepository.state.value.tracks.find { it.uri == uri }?.id }
                        if (ids.isNotEmpty()) MusicPlayback.play(ids)
                    }
            }
        } catch (e: Exception) {
            change(item.id) { if (it.state in listOf("Paused", "Cancelled")) it else it.copy(state = "Failed", error = e.message?.takeLast(1600) ?: "Download failed", line = "Tap retry to continue") }
            DownloadService.notifyFailed(context, current(item.id))
            scheduleRecoveryIfNeeded()
        }
    }
    private fun safeName(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(100).ifBlank { "Hertix playlist" }
    private fun export(file: File, mime: String, item: DownloadItem): String {
        checkRunning(item.id)
        if (item.options.folderUri.isNotBlank()) {
            val tree = DocumentFile.fromTreeUri(context, Uri.parse(item.options.folderUri)) ?: error("Choose your download folder again.")
            val target = tree.createFile(mime, file.name) ?: error("This folder is not writable. Choose another folder.")
            try { context.contentResolver.openOutputStream(target.uri)?.use { copyExport(file, it, item.id) } ?: error("Could not open the destination") }
            catch (e: Exception) { target.delete(); throw e }
            return target.uri.toString()
        }
        if (Build.VERSION.SDK_INT < 29) {
            // Scoped app storage is used on Android 8–9; no broad storage permission is requested.
            val target = File(workRoot, "saved/${item.id}/${file.name}").apply { parentFile?.mkdirs() }
            file.copyTo(target, overwrite = true)
            return androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", target).toString()
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Hertix/${if (mime == "application/zip") "Playlists" else if (item.audio) "Audio" else "Video"}")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create the download file")
        try {
            context.contentResolver.openOutputStream(uri)?.use { copyExport(file, it, item.id) } ?: error("Could not write the download file")
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { context.contentResolver.delete(uri, null, null); throw e }
        return uri.toString()
    }
    private fun copyExport(file: File, output: java.io.OutputStream, id: String) {
        file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { checkRunning(id); val n = input.read(buffer); if (n < 0) break; output.write(buffer, 0, n) } }
    }
    fun clearTemporary(): Long = synchronized(lock) {
        require(active.isEmpty()) { "Pause or finish active downloads before clearing temporary files." }
        var bytes = 0L
        val retained = _items.value.filter { !it.terminal }.map { it.id }.toSet()
        workRoot.listFiles()?.filter { it.name != "saved" && it.name !in retained }?.forEach { directory ->
            bytes += directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }; directory.deleteRecursively()
        }
        bytes
    }
    fun temporaryBytes(): Long = workRoot.walkTopDown().filter { it.isFile && !it.path.contains("${File.separator}saved${File.separator}") }.sumOf { it.length() }
}

internal fun cloudRetryDelay(attempt:Int):Long = (2000L shl attempt.coerceIn(0,7)).coerceAtMost(300000L)
