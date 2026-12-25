package com.pallavi.app

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.Service
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
import android.text.format.Formatter
import android.util.Rational
import android.util.Size
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class DlFile(val id: Long, val name: String, val size: Long, val mime: String)

data class SearchItem(val id: String, val title: String, val channel: String, val duration: String) {
    val url: String get() = "https://www.youtube.com/watch?v=$id"
}

/** Notification helpers (download progress / completion). */
object Notifs {
    const val CH_PROGRESS = "pallavi_download"
    const val CH_DONE = "pallavi_done"
    const val ID_PROGRESS = 2
    const val ID_DONE = 3

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_PROGRESS, "Downloads", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_DONE, "Download complete", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun openIntent(ctx: Context): PendingIntent =
        PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    fun progress(ctx: Context, text: String, percent: Int): Notification {
        val b = Notification.Builder(ctx, CH_PROGRESS)
            .setContentTitle("Pallavi")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openIntent(ctx))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (percent in 0..100) b.setProgress(100, percent, false) else b.setProgress(0, 0, true)
        return b.build()
    }

    fun done(ctx: Context, text: String, ok: Boolean): Notification =
        Notification.Builder(ctx, CH_DONE)
            .setContentTitle("Pallavi")
            .setContentText(text)
            .setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentIntent(openIntent(ctx))
            .setAutoCancel(true)
            .build()
}

/** Keeps downloads alive in the background and shows the progress notification. */
class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifs.ensureChannels(this)
        val n = Notifs.progress(this, "Starting download...", -1)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(Notifs.ID_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(Notifs.ID_PROGRESS, n)
        }
        return START_NOT_STICKY
    }
}

/** Music/video player service: plays in the background and shows the media notification with controls. */
class MusicService : MediaSessionService() {
    companion object {
        // the player must send the same User-Agent that was used to get the stream link
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
    }

    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                    androidx.media3.datasource.DefaultDataSource.Factory(this, http)
                )
            )
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK) // keep playing with the screen off
            .build()
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Toast.makeText(applicationContext, "Play error: " + error.errorCodeName, Toast.LENGTH_LONG).show()
            }
        })
        val callback = object : MediaSession.Callback {
            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>
            ): com.google.common.util.concurrent.ListenableFuture<MutableList<MediaItem>> {
                val fixed = mediaItems.map {
                    it.buildUpon().setUri(it.requestMetadata.mediaUri ?: it.localConfiguration?.uri).build()
                }.toMutableList()
                return com.google.common.util.concurrent.Futures.immediateFuture(fixed)
            }
        }
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(callback)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.let {
            it.player.release()
            it.release()
        }
        session = null
        super.onDestroy()
    }
}

// WebView that does not tell the page when the app goes to background
class BgWebView @JvmOverloads constructor(ctx: Context, attrs: android.util.AttributeSet? = null) : WebView(ctx, attrs) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(View.VISIBLE)
    }
}

// Keeps the app alive while the browser video plays in background
class WebPlayService : Service() {
    companion object { var control: ((String) -> Unit)? = null }

    private fun button(code: Int, icon: Int, label: String, act: String): Notification.Action {
        val pi = PendingIntent.getService(
            this, code, Intent(this, WebPlayService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), label, pi).build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            android.app.NotificationChannel("web", "Background play", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "web")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Pallavi is playing")
            .setContentIntent(open)
            .addAction(button(2, android.R.drawable.ic_media_pause, "Play / Pause", "toggle"))
            .addAction(button(3, android.R.drawable.ic_menu_close_clear_cancel, "Stop", "stop"))
            .setStyle(Notification.MediaStyle().setShowActionsInCompactView(0, 1))
            .build()
        startForeground(77, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        intent?.action?.let { control?.invoke(it) }
        if (intent?.action == "stop") stopSelf()
        return START_NOT_STICKY
    }
}

class MainActivity : Activity() {

    companion object {
        @Volatile private var busy = false // a download is running
        private var currentIsVideo = false
    }

    private var clearHistoryPending = false
    private var streamRequest = 0
    private val creditName = "Nageshwar_\uAA04"
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val mainHandler = Handler(Looper.getMainLooper())

    private val sites = listOf(
        Triple("YouTube", "https://m.youtube.com", "youtube.com"),
        Triple("Google", "https://www.google.com", "google.com"),
        Triple("Instagram", "https://www.instagram.com", "instagram.com"),
        Triple("Facebook", "https://m.facebook.com", "facebook.com"),
        Triple("X", "https://x.com", "x.com"),
        Triple("TikTok", "https://www.tiktok.com", "tiktok.com"),
        Triple("Vimeo", "https://vimeo.com", "vimeo.com"),
        Triple("Reddit", "https://www.reddit.com", "reddit.com"),
        Triple("Dailymotion", "https://www.dailymotion.com", "dailymotion.com"),
        Triple("Twitch", "https://m.twitch.tv", "twitch.tv"),
        Triple("Wikipedia", "https://www.wikipedia.org", "wikipedia.org"),
        Triple("SoundCloud", "https://m.soundcloud.com", "soundcloud.com")
    )
    private val labels = arrayOf(
        "Video quality: Best (up to 8K)", "8K (4320p)", "4K (2160p)", "1440p", "1080p", "720p", "480p", "360p"
    )
    private val heights = intArrayOf(0, 4320, 2160, 1440, 1080, 720, 480, 360)
    private val desktopUa =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private lateinit var prefs: SharedPreferences
    private lateinit var galaxy: SpaceBackgroundView
    private lateinit var themeViews: List<TextView>
    private var themeMode = 0
    private lateinit var panels: List<View>
    private lateinit var tabs: List<TextView>
    private lateinit var subTabs: List<TextView>
    private lateinit var bottomBar: View

    private lateinit var omniBox: EditText
    private lateinit var omniBtn: Button
    private lateinit var quality: Spinner
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView
    private lateinit var hint: TextView
    private lateinit var resultList: ListView
    private lateinit var resultAdapter: ArrayAdapter<SearchItem>

    private lateinit var web: WebView
    private lateinit var siteHome: View
    private lateinit var siteGrid: LinearLayout
    private lateinit var searchBox: EditText
    private lateinit var goBtn: Button
    private lateinit var btnSites: Button
    private lateinit var btnBack: Button
    private lateinit var btnFwd: Button
    private lateinit var btnReload: Button
    private lateinit var btnDesktop: Button
    private lateinit var downloadNowBtn: Button
    private lateinit var browseStatus: TextView

    private lateinit var libList: ListView
    private lateinit var libEmpty: TextView
    private lateinit var libAdapter: ArrayAdapter<DlFile>
    private lateinit var nowPlayingBtn: Button
    private lateinit var darkSwitch: Switch

    private val results = ArrayList<SearchItem>()
    private val musicFiles = ArrayList<DlFile>()
    private val videoFiles = ArrayList<DlFile>()
    private val otherFiles = ArrayList<DlFile>()
    private val shown = ArrayList<DlFile>()
    private val imageCache = ConcurrentHashMap<String, Bitmap>()

    private var dark = true
    private var desktopMode = false
    private var defaultUa = ""
    private var currentTab = 0
    private var libMode = 0
    private var askedMedia = false
    private var askedNotif = false
    private var ready = false
    private var searching = false
    private var webOpen = false
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var playerBox: FrameLayout? = null
    private var playerView: PlayerView? = null
    private var playerBar: View? = null
    private var popBtn: Button? = null

    private fun dpi(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun glass(radiusDp: Int, fill: String, stroke: String): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dpi(radiusDp).toFloat()
            setColor(Color.parseColor(fill))
            setStroke(dpi(1), Color.parseColor(stroke))
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Crash report: save the error, show it on next launch
        val crashFile = File(filesDir, "crash.txt")
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { crashFile.writeText(e.stackTraceToString().take(4000)) } catch (x: Exception) {}
            old?.uncaughtException(t, e)
        }
        if (crashFile.exists()) {
            val report = crashFile.readText()
            crashFile.delete()
            AlertDialog.Builder(this).setTitle("Last crash").setMessage(report)
                .setPositiveButton("Copy") { _, _ ->
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", report))
                }
                .setNegativeButton("Close", null).show()
        }
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("pallavi", MODE_PRIVATE)
        dark = prefs.getBoolean("dark", true)
        themeMode = prefs.getInt("space", 0)

        window.statusBarColor = Color.TRANSPARENT
        galaxy = SpaceBackgroundView(this)
        val root = findViewById<ViewGroup>(android.R.id.content)
        root.addView(galaxy, 0, ViewGroup.LayoutParams(MATCH, MATCH))

        bottomBar = findViewById(R.id.bottomBar)
        omniBox = findViewById(R.id.omniBox)
        omniBtn = findViewById(R.id.omniBtn)
        quality = findViewById(R.id.quality)
        bar = findViewById(R.id.bar)
        status = findViewById(R.id.status)
        hint = findViewById(R.id.hint)
        resultList = findViewById(R.id.resultList)
        web = findViewById(R.id.web)
        siteHome = findViewById(R.id.siteHome)
        siteGrid = findViewById(R.id.siteGrid)
        searchBox = findViewById(R.id.searchBox)
        goBtn = findViewById(R.id.goBtn)
        btnSites = findViewById(R.id.btnSites)
        btnBack = findViewById(R.id.btnBack)
        btnFwd = findViewById(R.id.btnFwd)
        btnReload = findViewById(R.id.btnReload)
        btnDesktop = findViewById(R.id.btnDesktop)
        downloadNowBtn = findViewById(R.id.downloadNowBtn)
        browseStatus = findViewById(R.id.browseStatus)
        libList = findViewById(R.id.libList)
        libEmpty = findViewById(R.id.libEmpty)
        nowPlayingBtn = findViewById(R.id.nowPlayingBtn)
        darkSwitch = findViewById(R.id.darkSwitch)
        themeViews = listOf(
            findViewById<TextView>(R.id.themeGalaxy),
            findViewById<TextView>(R.id.themeSolar)
        )

        panels = listOf<View>(
            findViewById<View>(R.id.panelHome),
            findViewById<View>(R.id.panelBrowse),
            findViewById<View>(R.id.panelLibrary),
            findViewById<View>(R.id.panelSettings)
        )
        tabs = listOf(
            findViewById<TextView>(R.id.tabHome),
            findViewById<TextView>(R.id.tabBrowse),
            findViewById<TextView>(R.id.tabLibrary),
            findViewById<TextView>(R.id.tabSettings)
        )
        subTabs = listOf(
            findViewById<TextView>(R.id.subMusic),
            findViewById<TextView>(R.id.subVideo),
            findViewById<TextView>(R.id.subOther)
        )
        findViewById<TextView>(R.id.creditHome).text = "Pallavi Created by $creditName"
        findViewById<TextView>(R.id.aboutText).text = "Pallavi Created by $creditName\nVersion 1.0"

        quality.adapter = qualityAdapter()
        quality.backgroundTintList = ColorStateList.valueOf(Color.WHITE)

        for (i in tabs.indices) {
            tabs[i].setOnClickListener { selectTab(i) }
        }
        for (i in subTabs.indices) {
            subTabs[i].setOnClickListener {
                libMode = i
                showLib()
            }
        }

        setupBrowser()
        buildSiteGrid()
        setupResults()
        setupLibrary()

        darkSwitch.isChecked = dark
        darkSwitch.setOnCheckedChangeListener { _, checked ->
            dark = checked
            prefs.edit().putBoolean("dark", checked).apply()
            applyTheme()
        }

        for (i in themeViews.indices) {
            themeViews[i].setOnClickListener {
                themeMode = i
                prefs.edit().putInt("space", i).apply()
                applyTheme()
            }
        }
        omniBtn.setOnClickListener { doSearch() }
        setupSuggestions()
        mainHandler.postDelayed(webWatcher, 2000)
        omniBox.setOnEditorActionListener { _, _, event ->
            if (event == null || event.action == KeyEvent.ACTION_DOWN) doSearch()
            true
        }
        nowPlayingBtn.setOnClickListener {
            withController { c ->
                if (c.mediaItemCount > 0) {
                    showPlayerOverlay(c, currentIsVideo)
                } else {
                    Toast.makeText(this, "Nothing is playing", Toast.LENGTH_SHORT).show()
                }
            }
        }
        downloadNowBtn.setOnClickListener {
            val u = if (webOpen) (web.url ?: "") else ""
            if (u.startsWith("http")) {
                showActions(u, "This page", null)
            } else {
                Toast.makeText(this, "Open a site and a video first", Toast.LENGTH_SHORT).show()
            }
        }

        applyTheme()
        selectTab(0)
        if (savedInstanceState == null) handleIntent(intent)
        showSplash(root)
        requestNotifPermission()
        startEngine()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (playerBox?.visibility == View.VISIBLE) closePlayer()
        handleIntent(intent)
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        playerView?.player = null
        (web.parent as? ViewGroup)?.removeView(web)
        mainHandler.removeCallbacks(webWatcher)
        WebPlayService.control = null
        web.destroy()
        stopService(Intent(this, WebPlayService::class.java))
        super.onDestroy()
    }

    private fun startEngine() {
        ready = false
        updateButtons()
        setStatus("Getting ready...")
        Thread {
            try {
                YoutubeDL.getInstance().init(application)
                FFmpeg.getInstance().init(application)
            } catch (e: Exception) {
                runOnUiThread { setStatus("Setup error: ${e.message}") }
                return@Thread
            }
            val last = prefs.getLong("lastUpdate", 0L)
            if (System.currentTimeMillis() - last > 12L * 60L * 60L * 1000L) {
                runOnUiThread { setStatus("Updating yt-dlp (once in a while, 10-30 seconds)...") }
                try {
                    YoutubeDL.getInstance().updateYoutubeDL(application, YoutubeDL.UpdateChannel.NIGHTLY)
                    prefs.edit().putLong("lastUpdate", System.currentTimeMillis()).apply()
                } catch (e: Exception) {
                    // bundled version will be used
                }
            }
            runOnUiThread {
                ready = true
                updateButtons()
                setStatus("Ready. Search for a video or paste a link.")
            }
        }.start()
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        if (i.action == Intent.ACTION_SEND) {
            val t = i.getStringExtra(Intent.EXTRA_TEXT)
            if (t != null) {
                omniBox.setText(extractUrl(t))
                selectTab(0)
            }
        } else if (i.action == Intent.ACTION_VIEW) {
            val u = i.dataString
            if (u != null && u.startsWith("http")) {
                selectTab(1)
                openSite(u)
            }
        }
    }

    private var warnedNotif = false

    // If notifications are off, offer to open the settings page
    private fun checkNotifEnabled() {
        if (warnedNotif || getSystemService(NotificationManager::class.java).areNotificationsEnabled()) return
        warnedNotif = true
        AlertDialog.Builder(this)
            .setTitle("Notifications are off")
            .setMessage("Turn on notifications to see downloads and player controls.")
            .setPositiveButton("Open settings") { _, _ ->
                startActivity(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                )
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33 && !askedNotif &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotif = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    // ---------- Theme / tabs ----------

    private fun applyTheme() {
        galaxy.applyMode(themeMode, dark)
        window.setBackgroundDrawable(ColorDrawable(Color.parseColor(if (dark) "#000004" else "#0B0F3B")))
        window.navigationBarColor = Color.parseColor(if (dark) "#04021A" else "#2A0B6B")
        bottomBar.setBackgroundColor(Color.parseColor(if (dark) "#66000000" else "#33000000"))
        val fill = if (dark) "#22FFFFFF" else "#33FFFFFF"
        val stroke = if (dark) "#44FFFFFF" else "#66FFFFFF"
        val bFill = if (dark) "#33FFFFFF" else "#44FFFFFF"
        val bStroke = if (dark) "#55FFFFFF" else "#88FFFFFF"
        for (box in listOf(omniBox, searchBox)) {
            box.background = glass(16, fill, stroke)
            box.setPadding(dpi(14), dpi(10), dpi(14), dpi(10))
            box.setTextColor(Color.WHITE)
            box.setHintTextColor(Color.parseColor("#CCFFFFFF"))
        }
        for (b in listOf(omniBtn, goBtn, downloadNowBtn, nowPlayingBtn, btnSites, btnBack, btnFwd, btnReload, btnDesktop)) {
            b.background = glass(14, bFill, bStroke)
            b.setPadding(dpi(10), dpi(10), dpi(10), dpi(10))
            b.setTextColor(Color.WHITE)
        }
        bar.progressTintList = ColorStateList.valueOf(Color.WHITE)
        bar.progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))
        web.setBackgroundColor(if (dark) Color.BLACK else Color.WHITE)
        styleTabs()
        styleSubTabs()
        styleThemeViews()
    }

    private fun styleThemeViews() {
        for (k in themeViews.indices) {
            if (k == themeMode) {
                themeViews[k].background = glass(16, "#55FFFFFF", "#99FFFFFF")
            } else {
                themeViews[k].setBackgroundColor(Color.TRANSPARENT)
            }
        }
    }

    private fun styleTabs() {
        for (k in tabs.indices) {
            if (k == currentTab) {
                tabs[k].background = glass(20, "#55FFFFFF", "#99FFFFFF")
            } else {
                tabs[k].setBackgroundColor(Color.TRANSPARENT)
            }
        }
    }

    private fun styleSubTabs() {
        for (k in subTabs.indices) {
            if (k == libMode) {
                subTabs[k].background = glass(16, "#55FFFFFF", "#99FFFFFF")
            } else {
                subTabs[k].setBackgroundColor(Color.TRANSPARENT)
            }
        }
    }

    private fun selectTab(i: Int) {
        currentTab = i
        for (k in panels.indices) {
            panels[k].visibility = if (k == i) View.VISIBLE else View.GONE
        }
        styleTabs()
        if (i == 2) {
            refreshFiles()
            if (!hasMediaPermission() && !askedMedia) {
                askedMedia = true
                requestMediaPermission()
            }
        }
    }

    private fun qualityAdapter(): ArrayAdapter<String> =
        object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, labels) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                return v
            }
        }

    private fun setStatus(t: String) {
        status.text = t
        browseStatus.text = t
    }

    private fun updateButtons() {
        omniBtn.isEnabled = ready
        downloadNowBtn.isEnabled = ready
    }

    private fun hideKeyboard(v: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(v.windowToken, 0)
    }

    // ---------- Images (thumbnails, favicons) ----------

    private fun fetchBitmap(url: String): Bitmap? {
        val conn = URL(url).openConnection()
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        return conn.getInputStream().use { BitmapFactory.decodeStream(it) }
    }

    private fun loadImage(key: String, iv: ImageView, loader: () -> Bitmap?) {
        iv.tag = key
        val cached = imageCache[key]
        if (cached != null) {
            iv.setImageBitmap(cached)
            return
        }
        iv.setImageDrawable(null)
        Thread {
            try {
                val bmp = loader()
                if (bmp != null) {
                    imageCache[key] = bmp
                    runOnUiThread { if (iv.tag == key) iv.setImageBitmap(bmp) }
                }
            } catch (e: Exception) {
                // stays empty
            }
        }.start()
    }

    // ---------- Splash ----------

    private fun showSplash(root: ViewGroup) {
        val splash = FrameLayout(this)
        splash.isClickable = true
        val bg = SpaceBackgroundView(this)
        bg.applyMode(themeMode, dark)
        splash.addView(bg, FrameLayout.LayoutParams(MATCH, MATCH))
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER
        val title = TextView(this)
        title.text = "Pallavi"
        title.textSize = 48f
        title.typeface = Typeface.DEFAULT_BOLD
        title.setTextColor(Color.WHITE)
        title.gravity = Gravity.CENTER
        title.alpha = 0f
        title.scaleX = 0.4f
        title.scaleY = 0.4f
        val credit = TextView(this)
        credit.textSize = 18f
        credit.setTextColor(Color.parseColor("#E6FFFFFF"))
        credit.gravity = Gravity.CENTER
        credit.setPadding(0, dpi(12), 0, 0)
        credit.alpha = 0f
        credit.translationY = dpi(24).toFloat()
        box.addView(title)
        box.addView(credit)
        splash.addView(box, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        root.addView(splash, ViewGroup.LayoutParams(MATCH, MATCH))

        title.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(900L).setInterpolator(OvershootInterpolator(1.6f)).start()

        val creditText = "Created by $creditName"
        credit.animate().alpha(1f).translationY(0f)
            .setStartDelay(700L).setDuration(500L).setInterpolator(DecelerateInterpolator()).start()
        val typer = ValueAnimator.ofInt(0, creditText.length)
        typer.startDelay = 800L
        typer.duration = 1000L
        typer.addUpdateListener { credit.text = creditText.substring(0, it.animatedValue as Int) }
        typer.start()

        title.postDelayed({
            title.animate().scaleX(1.08f).scaleY(1.08f).setDuration(500L).start()
        }, 1900L)
        splash.animate().alpha(0f).setStartDelay(3000L).setDuration(700L)
            .withEndAction { root.removeView(splash) }
            .start()
    }

    // ---------- Browser (sites home + web) ----------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupBrowser() {
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        defaultUa = s.userAgentString
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return false
                return !(u.startsWith("http://") || u.startsWith("https://"))
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                if (url != null && url != "about:blank" && !searchBox.hasFocus()) searchBox.setText(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                view?.evaluateJavascript("Object.defineProperty(document,'hidden',{get:function(){return false}});Object.defineProperty(document,'visibilityState',{get:function(){return 'visible'}});document.addEventListener('visibilitychange',function(e){e.stopImmediatePropagation()},true)", null)
                if (clearHistoryPending && url != "about:blank") {
                    clearHistoryPending = false
                    view?.clearHistory()
                }
                if (url != null && url != "about:blank" && !searchBox.hasFocus()) searchBox.setText(url)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
                if (view == null) return
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customCallback = callback
                view.setBackgroundColor(Color.BLACK)
                findViewById<ViewGroup>(android.R.id.content).addView(view, ViewGroup.LayoutParams(MATCH, MATCH))
            }

            override fun onHideCustomView() {
                hideCustomView()
            }
        }
        web.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            directDownload(url, userAgent, contentDisposition, mimetype)
        }

        btnSites.setOnClickListener { showSiteHome() }
        btnBack.setOnClickListener {
            if (webOpen && web.canGoBack()) web.goBack() else showSiteHome()
        }
        btnFwd.setOnClickListener { if (webOpen && web.canGoForward()) web.goForward() }
        btnReload.setOnClickListener { if (webOpen) web.reload() }
        btnDesktop.setOnClickListener {
            desktopMode = !desktopMode
            val ws = web.settings
            ws.userAgentString = if (desktopMode) desktopUa else defaultUa
            btnDesktop.text = if (desktopMode) "Mobile" else "Desktop"
            if (webOpen) web.reload()
        }
        goBtn.setOnClickListener { goSearch() }
        searchBox.setOnEditorActionListener { _, _, event ->
            if (event == null || event.action == KeyEvent.ACTION_DOWN) goSearch()
            true
        }
    }

    private fun buildSiteGrid() {
        siteGrid.removeAllViews()
        val perRow = 4
        var i = 0
        while (i < sites.size) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            for (k in 0 until perRow) {
                val idx = i + k
                val cell = LinearLayout(this)
                cell.orientation = LinearLayout.VERTICAL
                cell.gravity = Gravity.CENTER_HORIZONTAL
                cell.setPadding(0, dpi(10), 0, dpi(10))
                if (idx < sites.size) {
                    val (name, url, domain) = sites[idx]
                    val tile = FrameLayout(this)
                    tile.background = glass(18, "#33FFFFFF", "#55FFFFFF")
                    val icon = ImageView(this)
                    icon.scaleType = ImageView.ScaleType.FIT_CENTER
                    tile.addView(icon, FrameLayout.LayoutParams(dpi(36), dpi(36), Gravity.CENTER))
                    loadImage("fav:" + domain, icon) {
                        fetchBitmap("https://www.google.com/s2/favicons?sz=128&domain=" + domain)
                    }
                    cell.addView(tile, LinearLayout.LayoutParams(dpi(60), dpi(60)))
                    val label = TextView(this)
                    label.text = name
                    label.textSize = 11f
                    label.setTextColor(Color.WHITE)
                    label.gravity = Gravity.CENTER
                    label.maxLines = 1
                    label.setPadding(0, dpi(4), 0, 0)
                    cell.addView(label, LinearLayout.LayoutParams(WRAP, WRAP))
                    cell.setOnClickListener { openSite(url) }
                }
                row.addView(cell, LinearLayout.LayoutParams(0, WRAP, 1f))
            }
            siteGrid.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
            i += perRow
        }
    }

    private fun openSite(url: String) {
        // drop the blank page left behind by the Sites screen
        if (!webOpen) clearHistoryPending = true
        webOpen = true
        siteHome.visibility = View.GONE
        web.visibility = View.VISIBLE
        web.loadUrl(url)
    }

    private fun showSiteHome() {
        webOpen = false
        web.visibility = View.GONE
        web.loadUrl("about:blank")
        siteHome.visibility = View.VISIBLE
        searchBox.setText("")
    }

    private fun goSearch() {
        val q = searchBox.text.toString().trim()
        if (q.isEmpty()) return
        val host = Uri.parse(web.url ?: "").host ?: ""
        val target = when {
            q.startsWith("http://") || q.startsWith("https://") -> q
            q.contains(".") && !q.contains(" ") -> "https://$q"
            webOpen && host.contains("youtube.com") ->
                "https://m.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8")
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(q, "UTF-8")
        }
        hideKeyboard(searchBox)
        searchBox.clearFocus()
        openSite(target)
    }

    private fun hideCustomView() {
        val v = customView ?: return
        (v.parent as? ViewGroup)?.removeView(v)
        customView = null
        customCallback?.onCustomViewHidden()
        customCallback = null
    }

    // Direct file links (pdf, zip, mp4, ...) opened in the browser
    private fun directDownload(url: String, userAgent: String?, disposition: String?, mime: String?) {
        try {
            val name = URLUtil.guessFileName(url, disposition, mime)
            val req = DownloadManager.Request(Uri.parse(url))
            req.setMimeType(mime)
            req.addRequestHeader("User-Agent", userAgent ?: "")
            val cookie = CookieManager.getInstance().getCookie(url)
            if (cookie != null) req.addRequestHeader("Cookie", cookie)
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Pallavi/$name")
            (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            Toast.makeText(this, "Download started: $name", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not start this download", Toast.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (playerBox?.visibility == View.VISIBLE) {
            closePlayer()
        } else if (customView != null) {
            hideCustomView()
        } else if (currentTab == 1 && webOpen) {
            if (web.canGoBack()) web.goBack() else showSiteHome()
        } else if (currentTab != 0) {
            selectTab(0)
        } else {
            super.onBackPressed()
        }
    }

    // ---------- Home: one box for search or link ----------

    private fun setupResults() {
        resultAdapter = object : ArrayAdapter<SearchItem>(this@MainActivity, 0, results) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = getItem(position)!!
                val ctx = this@MainActivity
                val row = LinearLayout(ctx)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(dpi(6), dpi(8), dpi(6), dpi(8))
                val img = ImageView(ctx)
                img.scaleType = ImageView.ScaleType.CENTER_CROP
                img.setBackgroundColor(Color.parseColor("#33FFFFFF"))
                row.addView(img, LinearLayout.LayoutParams(dpi(128), dpi(72)))
                loadImage("yt:" + item.id, img) {
                    fetchBitmap("https://i.ytimg.com/vi/" + item.id + "/mqdefault.jpg")
                }
                val col = LinearLayout(ctx)
                col.orientation = LinearLayout.VERTICAL
                col.setPadding(dpi(10), 0, dpi(4), 0)
                val t = TextView(ctx)
                t.text = item.title
                t.textSize = 14f
                t.setTextColor(Color.WHITE)
                t.maxLines = 3
                t.ellipsize = TextUtils.TruncateAt.END
                val m = TextView(ctx)
                m.text = listOf(item.channel, item.duration).filter { it.isNotEmpty() }.joinToString("  |  ")
                m.textSize = 12f
                m.setTextColor(Color.parseColor("#CCFFFFFF"))
                m.maxLines = 1
                col.addView(t)
                col.addView(m)
                row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
                row.setOnClickListener {
                    showActions(item.url, item.title, "https://i.ytimg.com/vi/" + item.id + "/mqdefault.jpg")
                }
                return row
            }
        }
        resultList.adapter = resultAdapter
    }

    private fun extractUrl(text: String): String {
        val m = Regex("https?://\\S+").find(text)
        return (m?.value ?: text).trim()
    }

    private fun doSearch() {
        val q = omniBox.text.toString().trim()
        if (q.isEmpty()) return
        hideKeyboard(omniBox)
        suggestRequest++
        suggestPopup?.dismiss()
        var link = extractUrl(q)
        if (Regex("^[\\w-]+(\\.[\\w-]+)+/\\S*$").matches(link)) link = "https://$link"
        if (link.startsWith("http://") || link.startsWith("https://")) {
            showActions(link, "What do you want to do with this link?", null)
            return
        }
        if (!ready) {
            setStatus("Please wait, getting ready...")
            return
        }
        if (searching) return
        searching = true
        omniBtn.isEnabled = false
        hint.visibility = View.GONE
        setStatus("Searching...")
        Thread {
            var found: List<SearchItem> = emptyList()
            var err = ""
            try { found = fastSearch(q) } catch (e: Exception) {}
            // slower yt-dlp search only if the fast one gave nothing
            if (found.isEmpty()) for (attempt in 0..1) {
                try {
                    val req = YoutubeDLRequest("ytsearch15:" + q)
                    req.addOption("--flat-playlist")
                    req.addOption("--no-warnings")
                    req.addOption("--print", "%(id)s|||%(title)s|||%(channel,uploader)s|||%(duration)s")
                    if (attempt == 1) req.addOption("--extractor-args", "youtube:player_client=tv,android_vr")
                    val resp = YoutubeDL.getInstance().execute(req)
                    found = parseResults(resp.out)
                    if (found.isNotEmpty()) break
                } catch (e: Exception) {
                    val msg = e.message ?: "Unknown error"
                    err = msg.lines().lastOrNull { it.startsWith("ERROR") } ?: msg.take(200)
                }
            }
            runOnUiThread {
                searching = false
                omniBtn.isEnabled = ready
                if (found.isNotEmpty()) {
                    results.clear()
                    results.addAll(found)
                    resultAdapter.notifyDataSetChanged()
                    setStatus("Found " + found.size + " results. Tap one to play or download.")
                } else {
                    setStatus(if (err.isNotEmpty()) "Search error: " + err else "No results found")
                }
            }
        }.start()
    }

    // Direct YouTube search request: much faster than starting yt-dlp
    private fun fastSearch(q: String): List<SearchItem> {
        val c = java.net.URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            .openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 8000
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        val client = org.json.JSONObject().put("clientName", "WEB")
            .put("clientVersion", "2.20241210.00.00").put("hl", "en")
        val body = org.json.JSONObject()
            .put("context", org.json.JSONObject().put("client", client)).put("query", q)
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val text = c.inputStream.bufferedReader().use { it.readText() }
        val list = ArrayList<SearchItem>()
        fun walk(node: Any?) {
            if (list.size >= 20) return
            if (node is org.json.JSONArray) {
                for (i in 0 until node.length()) walk(node.opt(i))
            } else if (node is org.json.JSONObject) {
                val v = node.optJSONObject("videoRenderer")
                if (v != null) {
                    fun run(key: String) = v.optJSONObject(key)?.optJSONArray("runs")
                        ?.optJSONObject(0)?.optString("text") ?: ""
                    val id = v.optString("videoId")
                    val len = v.optJSONObject("lengthText")?.optString("simpleText") ?: ""
                    if (id.isNotEmpty()) list.add(SearchItem(id, run("title"), run("ownerText"), len))
                } else {
                    for (k in node.keys()) walk(node.opt(k))
                }
            }
        }
        walk(org.json.JSONObject(text))
        return list
    }

    // ---------- Search suggestions ----------

    private var suggestPopup: android.widget.ListPopupWindow? = null
    private var suggestRequest = 0
    private var pickingSuggestion = false
    private var suggestTask: Runnable? = null

    private fun setupSuggestions() {
        val popup = android.widget.ListPopupWindow(this)
        popup.anchorView = omniBox
        popup.isModal = false
        popup.inputMethodMode = android.widget.ListPopupWindow.INPUT_METHOD_NEEDED
        suggestPopup = popup
        omniBox.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                suggestTask?.let { mainHandler.removeCallbacks(it) }
                val request = ++suggestRequest
                val q = s.toString().trim()
                if (pickingSuggestion || !omniBox.hasFocus() || q.length < 2 || q.startsWith("http")) {
                    popup.dismiss()
                    return
                }
                val task = Runnable { loadSuggestions(q, request) }
                suggestTask = task
                mainHandler.postDelayed(task, 250)
            }
        })
    }

    private fun loadSuggestions(q: String, request: Int) {
        Thread {
            val items = try {
                val u = "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&ie=utf-8&oe=utf-8&q=" +
                    java.net.URLEncoder.encode(q, "UTF-8")
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 4000
                c.readTimeout = 4000
                val a = org.json.JSONArray(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray(1)
                List(minOf(a.length(), 6)) { a.getString(it) }
            } catch (e: Exception) {
                emptyList<String>()
            }
            runOnUiThread {
                val popup = suggestPopup ?: return@runOnUiThread
                if (request != suggestRequest || isDestroyed || items.isEmpty()) return@runOnUiThread
                popup.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, items))
                popup.setOnItemClickListener { _, _, pos, _ ->
                    pickingSuggestion = true
                    omniBox.setText(items[pos])
                    pickingSuggestion = false
                    doSearch()
                }
                popup.show()
            }
        }.start()
    }

    private fun parseResults(out: String): List<SearchItem> {
        val list = ArrayList<SearchItem>()
        for (line in out.lines()) {
            val p = line.split("|||")
            if (p.size < 4) continue
            val id = p[0].trim()
            if (id.isEmpty() || id == "NA") continue
            val secs = p[3].trim().toDoubleOrNull()?.toLong() ?: -1L
            val ch = p[2].trim()
            list.add(SearchItem(id, p[1].trim(), if (ch == "NA") "" else ch, formatDuration(secs)))
        }
        return list
    }

    private fun formatDuration(sec: Long): String {
        if (sec < 0) return ""
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }

    private fun showActions(url: String, title: String, thumb: String?) {
        val items = arrayOf(
            "Play video",
            "Download video",
            "Download music (MP3 with cover)"
        )
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> playStream(url, title, thumb, false)
                    1 -> startDownload(url, false)
                    else -> startDownload(url, true)
                }
            }
            .show()
    }

    // ---------- Own player (video + music) ----------

    private fun buildItem(uri: Uri, title: String, art: String?): MediaItem {
        val md = MediaMetadata.Builder().setTitle(title)
        if (art != null) md.setArtworkUri(Uri.parse(art))
        return MediaItem.Builder().setUri(uri).setMediaMetadata(md.build())
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .build()
    }

    private fun withController(action: (MediaController) -> Unit) {
        val c = controller
        if (c != null) {
            action(c)
            return
        }
        val pending = controllerFuture
        val f = if (pending != null && !pending.isDone) {
            pending
        } else {
            pending?.let { MediaController.releaseFuture(it) }
            val token = SessionToken(this, ComponentName(this, MusicService::class.java))
            MediaController.Builder(this, token).buildAsync().also { controllerFuture = it }
        }
        f.addListener({
            if (isDestroyed) return@addListener
            try {
                val mc = f.get()
                controller = mc
                mc.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        continueInBrowser(mc)
                    }
                })
                action(mc)
            } catch (e: Exception) {
                Toast.makeText(this, "Could not start the player", Toast.LENGTH_LONG).show()
            }
        }, Executor { r -> mainHandler.post(r) })
    }

    private fun openPlayer(items: List<MediaItem>, start: Int, video: Boolean) {
        withController { mc ->
            mc.setMediaItems(items, start, 0L)
            mc.prepare()
            mc.play()
            showPlayerOverlay(mc, video)
            checkNotifEnabled()
        }
    }

    private fun showPlayerOverlay(mc: MediaController, video: Boolean) {
        currentIsVideo = video
        try {
            if (playerView == null) {
                val pv = PlayerView(this)
                pv.setBackgroundColor(Color.BLACK)
                val box = FrameLayout(this)
                box.setBackgroundColor(Color.BLACK)
                box.addView(pv, FrameLayout.LayoutParams(MATCH, MATCH))
                val barRow = LinearLayout(this)
                barRow.orientation = LinearLayout.HORIZONTAL
                val close = Button(this)
                close.text = "Close"
                close.setTextColor(Color.WHITE)
                close.background = glass(14, "#66000000", "#88FFFFFF")
                close.setPadding(dpi(14), dpi(8), dpi(14), dpi(8))
                close.setOnClickListener { closePlayer() }
                val pop = Button(this)
                pop.text = "Pop-up"
                pop.setTextColor(Color.WHITE)
                pop.background = glass(14, "#66000000", "#88FFFFFF")
                pop.setPadding(dpi(14), dpi(8), dpi(14), dpi(8))
                pop.setOnClickListener { enterPopup() }
                val popLp = LinearLayout.LayoutParams(WRAP, WRAP)
                popLp.setMargins(dpi(8), 0, 0, 0)
                barRow.addView(close, LinearLayout.LayoutParams(WRAP, WRAP))
                barRow.addView(pop, popLp)
                val lp = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START)
                lp.setMargins(dpi(12), dpi(28), 0, 0)
                box.addView(barRow, lp)
                playerBar = barRow
                popBtn = pop
                findViewById<ViewGroup>(android.R.id.content).addView(box, ViewGroup.LayoutParams(MATCH, MATCH))
                playerView = pv
                playerBox = box
            }
            val pv = playerView!!
            pv.player = mc
            pv.keepScreenOn = video
            web.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){m.pause()})", null)
            popBtn?.visibility = if (video) View.VISIBLE else View.GONE
            pv.controllerShowTimeoutMs = if (video) 3000 else 0
            pv.showController()
            playerBox!!.visibility = View.VISIBLE
        } catch (e: Throwable) {
            Toast.makeText(this, "Player error: " + e.message, Toast.LENGTH_LONG).show()
        }
    }

    // Pop-up player: video keeps playing in a small floating window over other apps
    private fun enterPopup() {
        if (!currentIsVideo) {
            Toast.makeText(this, "Pop-up works for videos", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        } catch (e: Exception) {
            Toast.makeText(this, "Pop-up is not supported on this phone", Toast.LENGTH_LONG).show()
        }
    }

    // ---------- Browser background play and pop-up ----------

    private var webHome: ViewGroup? = null
    private var webIndex = 0
    private var webParams: ViewGroup.LayoutParams? = null

    private fun onWatchPage(): Boolean {
        val u = web.url ?: return false
        return currentTab == 1 && webOpen && (u.contains("/watch") || u.contains("/shorts/") || u.contains("youtu.be/"))
    }

    private var webWasPlaying = false

    // every 2 seconds: show the notification as soon as a browser video starts playing
    private val webWatcher: Runnable = object : Runnable {
        override fun run() {
            val u = web.url ?: ""
            if (u.contains("/watch") || u.contains("/shorts/") || u.contains("youtu.be/")) {
                web.evaluateJavascript("(function(){return Array.prototype.some.call(document.querySelectorAll('video'),function(v){return !v.paused})})()") { result ->
                    val playing = result == "true"
                    if (playing && !webWasPlaying) startWebService()
                    webWasPlaying = playing
                }
            } else {
                webWasPlaying = false
                stopService(Intent(this@MainActivity, WebPlayService::class.java))
            }
            mainHandler.postDelayed(this, 2000)
        }
    }

    private fun startWebService() {
        WebPlayService.control = { act ->
            val js = if (act == "stop") "document.querySelectorAll('video').forEach(function(v){v.pause()})"
                else "var v=document.querySelector('video');if(v){v.paused?v.play():v.pause()}"
            web.evaluateJavascript(js, null)
        }
        try { startForegroundService(Intent(this, WebPlayService::class.java)) } catch (e: Exception) {}
    }

    private fun enterWebPopup() {
        // remember if the video was playing, and resume it if the move to pop-up pauses it
        web.evaluateJavascript("var v=document.querySelector('video');window.__was=!!(v&&!v.paused)", null)
        for (wait in longArrayOf(400L, 1200L, 2500L)) {
            mainHandler.postDelayed({
                if (!isDestroyed && isInPictureInPictureMode) {
                    web.evaluateJavascript("var v=document.querySelector('video');if(window.__was&&v&&v.paused)v.play()", null)
                }
            }, wait)
        }
        if (customView == null) {
            val home = web.parent as? ViewGroup ?: return
            webHome = home
            webIndex = home.indexOfChild(web)
            webParams = web.layoutParams
            home.removeView(web)
            findViewById<ViewGroup>(android.R.id.content).addView(web, ViewGroup.LayoutParams(MATCH, MATCH))
            web.evaluateJavascript("""(function(){
                var v=document.querySelector('video'); if(!v) return;
                var saved=window.__pip=[];
                function set(e,css){saved.push([e,e.getAttribute('style')]); e.style.cssText+=';'+css;}
                set(v,'position:fixed!important;left:0!important;top:0!important;width:100vw!important;height:100vh!important;object-fit:contain!important;background:#000!important;z-index:2147483647!important');
                for(var e=v; e && e!==document.body; e=e.parentElement){
                    var p=e.parentElement;
                    Array.prototype.forEach.call(p.children,function(c){if(c!==e && c.tagName!=='SCRIPT' && c.tagName!=='STYLE') set(c,'display:none!important');});
                    set(p,'transform:none!important;filter:none!important;contain:none!important;overflow:visible!important;margin:0!important;padding:0!important;background:#000!important');
                }
                window.scrollTo(0,0);
            })()""", null)
        }
        try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        } catch (e: Exception) {
            restoreWeb()
        }
    }

    private fun restoreWeb() {
        val home = webHome ?: return
        (web.parent as? ViewGroup)?.removeView(web)
        home.addView(web, webIndex, webParams)
        webHome = null
        web.evaluateJavascript("(window.__pip||[]).reverse().forEach(function(x){if(x[1]===null)x[0].removeAttribute('style');else x[0].setAttribute('style',x[1])});window.__pip=[]", null)
    }

    override fun onResume() {
        super.onResume()
        if (!isInPictureInPictureMode) {
            restoreWeb()
            openPendingWeb()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // pop-up opens only from the Pop-up button, never automatically
        if (playerBox?.visibility != View.VISIBLE && onWatchPage()) startWebService()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        playerBar?.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        playerView?.useController = !isInPictureInPictureMode
        if (!isInPictureInPictureMode) restoreWeb()
    }

    override fun onStop() {
        super.onStop()
        // the pop-up window was dismissed: stop the video
        if (isInPictureInPictureMode && currentIsVideo) controller?.pause()
        val screenOn = getSystemService(android.os.PowerManager::class.java).isInteractive
        if (isInPictureInPictureMode && webHome != null && screenOn) {
            // pop-up was closed by the user
            web.evaluateJavascript("document.querySelectorAll('video').forEach(function(v){v.pause()})", null)
            stopService(Intent(this, WebPlayService::class.java))
        } else if (onWatchPage()) {
            startWebService()
        }
    }

    private fun closePlayer() {
        playerBox?.visibility = View.GONE
        if (currentIsVideo) controller?.pause()
        playerView?.player = null
    }

    // Play directly inside Pallavi (no YouTube site or app)
    private var lastStreamUrl: String? = null
    private var lastStreamTitle: String? = null
    private var pendingWebUrl: String? = null

    // YouTube stopped the direct link: continue from the same time in the built-in browser
    private fun continueInBrowser(mc: MediaController) {
        val url = lastStreamUrl ?: return
        if (mc.currentMediaItem?.mediaMetadata?.title?.toString() != lastStreamTitle) return
        if (!url.contains("youtube.com") && !url.contains("youtu.be")) return
        lastStreamUrl = null
        val join = if (url.contains("?")) "&" else "?"
        pendingWebUrl = url + join + "t=" + (mc.currentPosition / 1000) + "s"
        if (!isInPictureInPictureMode) openPendingWeb()
    }

    private fun openPendingWeb() {
        val url = pendingWebUrl ?: return
        pendingWebUrl = null
        closePlayer()
        selectTab(1)
        openSite(url)
        setStatus("Playing in browser")
        for (wait in longArrayOf(1500L, 3000L, 5000L)) {
            mainHandler.postDelayed({
                if (!isDestroyed && currentTab == 1) {
                    web.evaluateJavascript("var v=document.querySelector('video');if(v&&v.paused){v.muted=false;v.play()}", null)
                }
            }, wait)
        }
    }

    private fun playStream(url: String, title: String, thumb: String?, audio: Boolean) {
        // YouTube blocks direct links after a while, so play its videos in the built-in browser
        if (url.contains("youtube.com") || url.contains("youtu.be")) {
            streamRequest++
            lastStreamUrl = null
            controller?.pause()
            pendingWebUrl = url
            openPendingWeb()
            return
        }
        if (!ready) {
            setStatus("Please wait, getting ready...")
            return
        }
        setStatus("Loading stream...")
        val request = ++streamRequest
        Thread {
            var link: Uri? = null
            var agent: String? = null
            var err = ""
            // 1) try to stream, but only use a link that the server really accepts
            for (client in listOf("android_vr", "", "tv", "ios")) {
                if (request != streamRequest) return@Thread
                try {
                    val req = YoutubeDLRequest(url)
                    req.addOption("--no-playlist")
                    req.addOption("-f", if (audio) "ba[ext=m4a]/ba/b" else "18/b[height<=720][ext=mp4]/b")
                    req.addOption("--print", "%(url)s")
                    req.addOption("--print", "%(http_headers.User-Agent)s")
                    if (client.isNotEmpty()) req.addOption("--extractor-args", "youtube:player_client=$client")
                    val lines = YoutubeDL.getInstance().execute(req).out.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    val d = lines.firstOrNull { it.startsWith("http") } ?: continue
                    val ua = lines.lastOrNull { !it.startsWith("http") && it != "NA" }
                    val code = probe(d, ua)
                    if (code in 200..299) {
                        link = Uri.parse(d)
                        agent = ua
                        break
                    }
                    err = "HTTP $code"
                } catch (e: Exception) {
                    err = errorLine(e)
                }
            }
            runOnUiThread {
                if (request != streamRequest || isDestroyed) return@runOnUiThread
                val l = link
                if (l == null) {
                    // update yt-dlp again on the next app start
                    prefs.edit().putLong("lastUpdate", 0L).apply()
                    if (url.contains("youtube.com") || url.contains("youtu.be")) {
                        // stream inside the built-in browser instead (no download)
                        selectTab(1)
                        openSite(url)
                        setStatus("Playing in browser. Reason: " + err.ifEmpty { "no stream link" })
                        // start the video by itself once the page has loaded
                        for (wait in longArrayOf(1500L, 3000L, 5000L)) {
                            mainHandler.postDelayed({
                                if (request == streamRequest && !isDestroyed && currentTab == 1) {
                                    web.evaluateJavascript("var v=document.querySelector('video');if(v&&v.paused){v.muted=false;v.play()}", null)
                                }
                            }, wait)
                        }
                    } else {
                        setStatus("Could not stream this one. $err")
                    }
                } else {
                    setStatus(if (audio) "Playing music" else "Playing video")
                    MusicService.http.setUserAgent(agent)
                    lastStreamUrl = url
                    lastStreamTitle = title
                    openPlayer(listOf(buildItem(l, title, thumb)), 0, !audio)
                }
            }
        }.start()
    }

    private fun probe(link: String, agent: String?): Int = try {
        val c = java.net.URL(link).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 6000
        if (agent != null) c.setRequestProperty("User-Agent", agent)
        c.setRequestProperty("Range", "bytes=0-")
        val code = c.responseCode
        c.disconnect()
        code
    } catch (e: Exception) {
        0
    }

    private fun errorLine(e: Exception): String {
        val msg = e.message ?: "Unknown error"
        return msg.lines().lastOrNull { it.startsWith("ERROR") } ?: msg.take(200)
    }

    // ---------- Library: Music / Videos / Other ----------

    private fun uriOf(f: DlFile): Uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, f.id)

    private fun kindOf(f: DlFile): Int {
        val m = f.mime.lowercase()
        if (m.startsWith("audio")) return 0
        if (m.startsWith("video")) return 1
        val ext = f.name.substringAfterLast('.', "").lowercase()
        if (ext in setOf("mp3", "m4a", "opus", "ogg", "flac", "wav", "aac")) return 0
        if (ext in setOf("mp4", "mkv", "webm", "mov", "avi", "3gp")) return 1
        return 2
    }

    private fun setupLibrary() {
        libAdapter = object : ArrayAdapter<DlFile>(this@MainActivity, 0, shown) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val f = getItem(position)!!
                val ctx = this@MainActivity
                val row = LinearLayout(ctx)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(dpi(6), dpi(8), dpi(6), dpi(8))
                val img = ImageView(ctx)
                img.scaleType = ImageView.ScaleType.CENTER_CROP
                img.setBackgroundColor(Color.parseColor("#33FFFFFF"))
                row.addView(img, LinearLayout.LayoutParams(dpi(96), dpi(54)))
                if (kindOf(f) != 2) {
                    loadImage("loc:" + f.id, img) {
                        contentResolver.loadThumbnail(uriOf(f), Size(dpi(120), dpi(68)), null)
                    }
                }
                val col = LinearLayout(ctx)
                col.orientation = LinearLayout.VERTICAL
                col.setPadding(dpi(10), 0, dpi(4), 0)
                val t = TextView(ctx)
                t.text = f.name.substringBeforeLast('.', f.name)
                t.textSize = 14f
                t.setTextColor(Color.WHITE)
                t.maxLines = 2
                t.ellipsize = TextUtils.TruncateAt.END
                val m = TextView(ctx)
                m.text = Formatter.formatShortFileSize(ctx, f.size)
                m.textSize = 12f
                m.setTextColor(Color.parseColor("#CCFFFFFF"))
                col.addView(t)
                col.addView(m)
                row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
                row.setOnClickListener { onLibClick(position) }
                row.setOnLongClickListener {
                    confirmDelete(f)
                    true
                }
                return row
            }
        }
        libList.adapter = libAdapter
    }

    private fun onLibClick(pos: Int) {
        if (pos < 0 || pos >= shown.size) return
        if (libMode == 2) {
            openFile(shown[pos])
            return
        }
        val items = shown.map {
            buildItem(uriOf(it), it.name.substringBeforeLast('.', it.name), null)
        }
        openPlayer(items, pos, libMode == 1)
    }

    private fun showLib() {
        shown.clear()
        shown.addAll(
            when (libMode) {
                0 -> musicFiles
                1 -> videoFiles
                else -> otherFiles
            }
        )
        libAdapter.notifyDataSetChanged()
        libEmpty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        styleSubTabs()
    }

    private fun hasMediaPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestMediaPermission() {
        val perms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        requestPermissions(perms, 1)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) refreshFiles()
    }

    private fun refreshFiles() {
        musicFiles.clear()
        videoFiles.clear()
        otherFiles.clear()
        try {
            val proj = arrayOf(
                MediaStore.Downloads._ID,
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE,
                MediaStore.Downloads.MIME_TYPE
            )
            contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj,
                MediaStore.Downloads.RELATIVE_PATH + " LIKE ?", arrayOf("Download/Pallavi%"),
                MediaStore.Downloads.DATE_ADDED + " DESC"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val iSize = c.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                val iMime = c.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
                while (c.moveToNext()) {
                    val f = DlFile(
                        c.getLong(iId),
                        c.getString(iName) ?: "file",
                        c.getLong(iSize),
                        c.getString(iMime) ?: "*/*"
                    )
                    when (kindOf(f)) {
                        0 -> musicFiles.add(f)
                        1 -> videoFiles.add(f)
                        else -> otherFiles.add(f)
                    }
                }
            }
        } catch (e: Exception) {
            // lists stay empty
        }
        showLib()
    }

    private fun openFile(f: DlFile) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uriOf(f), f.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(this, "No app found to open this file", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(f: DlFile) {
        AlertDialog.Builder(this)
            .setTitle("Delete this file?")
            .setMessage(f.name)
            .setPositiveButton("Delete") { _, _ ->
                try {
                    contentResolver.delete(uriOf(f), null, null)
                    refreshFiles()
                } catch (e: Exception) {
                    Toast.makeText(this, "Could not delete this file", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Download ----------

    private fun buildRequest(url: String, tmp: File, choice: Int, attempt: Int, audio: Boolean): YoutubeDLRequest {
        val req = YoutubeDLRequest(url)
        req.addOption("--no-playlist")
        req.addOption("--retries", "3")
        req.addOption("--socket-timeout", "30")
        req.addOption("-N", "16")
        req.addOption("--http-chunk-size", "10M") // helps against server-side slowdown
        req.addOption("-o", tmp.absolutePath + "/%(title).150B.%(ext)s")

        if (attempt >= 1) {
            req.addOption("--extractor-args", "youtube:player_client=tv,android_vr")
        }

        if (audio) {
            req.addOption("-f", "ba/b")
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
            req.addOption("--audio-quality", "2")
            if (attempt == 0) {
                // cover art + tags inside the MP3 (first try only; retries skip it)
                req.addOption("--embed-thumbnail")
                req.addOption("--convert-thumbnails", "jpg")
                req.addOption("--embed-metadata")
            }
            return req
        }

        val h = heights[choice]
        val cap = if (h > 0) "[height<=$h]" else ""
        val fmt = when (attempt) {
            0 -> "bv*$cap+ba/b$cap/b"
            1 -> "b$cap/b"
            else -> "best"
        }
        req.addOption("-f", fmt)
        req.addOption("--merge-output-format", "mp4/mkv")
        return req
    }

    private fun startDownload(url: String, audio: Boolean) {
        if (busy) {
            Toast.makeText(this, "A download is already running", Toast.LENGTH_SHORT).show()
            return
        }
        if (!ready) {
            setStatus("Please wait, getting ready...")
            return
        }
        val tmp = File(getExternalFilesDir(null), "tmp")
        val choice = quality.selectedItemPosition
        val label = if (audio) "Music" else "Video"
        val nm = getSystemService(NotificationManager::class.java)

        busy = true
        bar.progress = 0
        setStatus("Starting $label download...")
        checkNotifEnabled()
        Notifs.ensureChannels(this)
        try {
            startForegroundService(Intent(this, DownloadService::class.java))
        } catch (e: Exception) {
            // download still runs while the app is open
        }

        Thread {
            var lastError = "Unknown error"
            var done = false
            var files: List<File> = emptyList()
            var lastNotif = 0L
            var lastP = -1
            for (attempt in 0..2) {
                try {
                    tmp.deleteRecursively()
                    tmp.mkdirs()
                    if (attempt > 0) {
                        runOnUiThread { setStatus("Trying another method (${attempt + 1}/3)...") }
                    }
                    val req = buildRequest(url, tmp, choice, attempt, audio)
                    YoutubeDL.getInstance().execute(req) { progress, _, _ ->
                        val p = progress.toInt().coerceIn(0, 100)
                        val now = System.currentTimeMillis()
                        if (p != lastP && now - lastNotif > 800L) {
                            lastP = p
                            lastNotif = now
                            nm.notify(
                                Notifs.ID_PROGRESS,
                                Notifs.progress(this@MainActivity, label + " " + p + "%", p)
                            )
                        }
                        runOnUiThread {
                            bar.progress = p
                            setStatus("Downloading $label: $p%")
                        }
                    }
                    val skip = setOf("jpg", "jpeg", "png", "webp", "vtt", "srt", "json", "part", "ytdl", "temp")
                    val found = tmp.listFiles()
                        ?.filter { it.isFile && it.extension.lowercase() !in skip }
                        ?: emptyList()
                    if (found.isEmpty()) throw Exception("No file was downloaded")
                    files = found
                    break
                } catch (e: Exception) {
                    val msg = e.message ?: "Unknown error"
                    lastError = msg.lines().lastOrNull { it.startsWith("ERROR") } ?: msg.take(300)
                }
            }
            // saving is outside the retry loop, so a save error doesn't download (or save) again
            if (files.isNotEmpty()) {
                runOnUiThread { setStatus("Saving file...") }
                try {
                    files.forEach { saveToDownloads(it) }
                    done = true
                } catch (e: Exception) {
                    lastError = "Could not save the file: ${e.message}"
                }
            }
            tmp.deleteRecursively()
            runOnUiThread {
                stopService(Intent(this, DownloadService::class.java))
                busy = false
                if (done) {
                    bar.progress = 100
                    setStatus("Done! Find it in the Library tab ($label).")
                    nm.notify(Notifs.ID_DONE, Notifs.done(this, "$label download complete", true))
                    refreshFiles()
                } else {
                    setStatus("Error: $lastError")
                    nm.notify(Notifs.ID_DONE, Notifs.done(this, "Download failed", false))
                }
            }
        }.start()
    }

    private fun saveToDownloads(file: File) {
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "mkv" -> "video/x-matroska"
            "opus" -> "audio/opus"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Pallavi")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw Exception("Storage refused the file")
        try {
            val out = contentResolver.openOutputStream(uri) ?: throw Exception("Cannot write to storage")
            out.use { o -> file.inputStream().use { it.copyTo(o) } }
            val finished = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            contentResolver.update(uri, finished, null, null)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null) // don't leave a broken file behind
            throw e
        }
    }
}

/** Animated space background: a realistic galaxy (Milky Way band, nebulae, spiral galaxy) or the Solar System. */
class SpaceBackgroundView(context: Context) : View(context) {

    private val twoPi = (2.0 * PI).toFloat()
    private val density = context.resources.displayMetrics.density

    private var mode = 0 // 0 = galaxy, 1 = solar system
    private var isDarkTheme = true
    private var phase = 0f

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#D9C9A0")
        alpha = 150
    }
    private val beltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C8B8A6")
        alpha = 170
        strokeCap = Paint.Cap.ROUND
    }
    private val bandPaints = Array(2) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val gPaints = Array(4) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    // ----- stars (both modes)
    private val starCount = 220
    private val starX = FloatArray(starCount)
    private val starY = FloatArray(starCount)
    private val starSize = FloatArray(starCount)
    private val starLayer = IntArray(starCount)
    private val starTw = IntArray(starCount)
    private val starOff = FloatArray(starCount)
    private val starAlpha = IntArray(starCount)
    private val starColor = IntArray(starCount)
    private val starBright = BooleanArray(starCount)

    // ----- Milky Way band
    private val bandCount = 360
    private val bandX = FloatArray(bandCount)
    private val bandY = FloatArray(bandCount)
    private val bandPts = Array(2) { FloatArray(bandCount) }
    private val dustCount = 7
    private val dustX = FloatArray(dustCount)
    private val dustY = FloatArray(dustCount)
    private val dustS = FloatArray(dustCount)
    private var dustBase = 0f
    private var bandShader: LinearGradient? = null
    private var dustShader: RadialGradient? = null

    // ----- nebula clouds
    private val cloudCount = 5
    private val cloudHex = arrayOf("#E91E63", "#3F7FFF", "#00BCD4", "#7B1FA2", "#FF8F00")
    private val cloudAlpha = intArrayOf(56, 50, 38, 62, 26)
    private val cloudRf = floatArrayOf(0.42f, 0.46f, 0.36f, 0.50f, 0.30f)
    private val cloudX = floatArrayOf(0.22f, 0.78f, 0.70f, 0.30f, 0.55f)
    private val cloudY = floatArrayOf(0.30f, 0.22f, 0.74f, 0.68f, 0.48f)
    private val cloudRad = FloatArray(cloudCount)
    private var cloudShaders: List<RadialGradient> = emptyList()
    private var cloudShaders2: List<RadialGradient> = emptyList()

    // ----- spiral galaxy
    private val dotN = 720
    private val dotR = FloatArray(dotN)
    private val dotT = FloatArray(dotN)
    private val dotFlat = FloatArray(dotN)
    private val dotGrp = IntArray(dotN)
    private val grpCount = IntArray(4)
    private val gCnt = IntArray(4)
    private var gPts: Array<FloatArray> = arrayOf()
    private var galCx = 0f
    private var galCy = 0f
    private var galR = 0f
    private val dgX = floatArrayOf(0.12f, 0.86f, 0.20f, 0.90f)
    private val dgY = floatArrayOf(0.12f, 0.38f, 0.88f, 0.80f)
    private val dgRot = floatArrayOf(20f, -35f, 60f, -10f)
    private val dgSize = floatArrayOf(0.7f, 0.5f, 0.55f, 0.8f)
    private val distantR = 22f * density
    private val distantWarm = RadialGradient(
        0f, 0f, distantR,
        intArrayOf(Color.argb(150, 255, 235, 200), Color.argb(50, 255, 200, 150), 0),
        floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP
    )
    private val distantCool = RadialGradient(
        0f, 0f, distantR,
        intArrayOf(Color.argb(140, 200, 220, 255), Color.argb(46, 160, 190, 255), 0),
        floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP
    )

    // ----- solar system
    private val pOrbit = floatArrayOf(0.12f, 0.19f, 0.27f, 0.36f, 0.50f, 0.62f, 0.73f, 0.84f)
    private val pSize = floatArrayOf(3.2f, 5.5f, 6.0f, 4.2f, 13f, 11f, 8f, 7.8f)
    private val pColor = arrayOf("#B5B5B5", "#E8CDA2", "#2F6FDB", "#C1440E", "#D8B48F", "#E3CF9F", "#8FE3E8", "#3F5BD8")
    private val pK = intArrayOf(16, 12, 9, 7, 4, 3, 2, 1)
    private val pOff = FloatArray(8)
    private val planetShaders = ArrayList<RadialGradient>()
    private val beltN = 220
    private val beltR = FloatArray(beltN)
    private val beltA = FloatArray(beltN)
    private val beltPts = FloatArray(beltN * 2)
    private var sunR = 0f
    private var sunCore: RadialGradient? = null
    private var sunCorona: RadialGradient? = null

    private fun pc(hex: String): Int = Color.parseColor(hex)

    private fun mix(a: Int, b: Int, t: Float): Int {
        val r = (Color.red(a) * (1f - t) + Color.red(b) * t).toInt()
        val g = (Color.green(a) * (1f - t) + Color.green(b) * t).toInt()
        val bl = (Color.blue(a) * (1f - t) + Color.blue(b) * t).toInt()
        return Color.rgb(r, g, bl)
    }

    init {
        val rnd = Random(11)

        for (i in 0 until starCount) {
            starX[i] = rnd.nextFloat()
            starY[i] = rnd.nextFloat()
            val u = rnd.nextFloat()
            starSize[i] = 0.5f + 2.6f * u * u * u
            starBright[i] = starSize[i] > 1.9f
            starLayer[i] = 1 + rnd.nextInt(3)
            starTw[i] = 20 + rnd.nextInt(21)
            starOff[i] = rnd.nextFloat() * twoPi
            starAlpha[i] = 110 + rnd.nextInt(146)
            val v = rnd.nextInt(100)
            starColor[i] = when {
                v < 8 -> pc("#9BB0FF")
                v < 30 -> pc("#CAD7FF")
                v < 60 -> Color.WHITE
                v < 80 -> pc("#FFF4E8")
                v < 93 -> pc("#FFD2A1")
                else -> pc("#FFB38A")
            }
        }

        for (i in 0 until bandCount) {
            bandX[i] = rnd.nextFloat()
            bandY[i] = (rnd.nextFloat() + rnd.nextFloat() + rnd.nextFloat() - 1.5f) / 1.5f
        }
        for (i in 0 until dustCount) {
            dustX[i] = rnd.nextFloat()
            dustY[i] = (rnd.nextFloat() - 0.5f) * 1.6f
            dustS[i] = 0.6f + rnd.nextFloat() * 0.8f
        }
        bandPaints[0].color = pc("#DDE6FF")
        bandPaints[0].alpha = 150
        bandPaints[0].strokeCap = Paint.Cap.ROUND
        bandPaints[0].strokeWidth = 1.4f * density
        bandPaints[1].color = pc("#FFF1DC")
        bandPaints[1].alpha = 90
        bandPaints[1].strokeCap = Paint.Cap.ROUND
        bandPaints[1].strokeWidth = 1.0f * density

        for (i in 0 until dotN) {
            val arm = i % 4
            val u = rnd.nextFloat()
            val r = 0.03f + 0.97f * Math.pow(u.toDouble(), 1.6).toFloat()
            dotR[i] = r
            val jitter = (rnd.nextFloat() - 0.5f) * (0.9f - 0.5f * r)
            dotT[i] = if (r < 0.14f) rnd.nextFloat() * twoPi else arm * (twoPi / 4f) + 4.4f * r + jitter
            dotFlat[i] = 0.38f + 0.45f * (1f - minOf(1f, r / 0.22f))
            val grp = if (r < 0.2f) {
                0
            } else {
                val v = rnd.nextFloat()
                if (v < 0.55f) 1 else if (v < 0.85f) 2 else 3
            }
            dotGrp[i] = grp
            grpCount[grp]++
        }
        gPts = Array(4) { FloatArray(maxOf(2, grpCount[it] * 2)) }
        val gColors = arrayOf("#FFE2A8", "#BFD2FF", "#FFFFFF", "#FFB0D0")
        val gAlpha = intArrayOf(210, 190, 120, 160)
        for (g in 0 until 4) {
            gPaints[g].color = pc(gColors[g])
            gPaints[g].alpha = gAlpha[g]
            gPaints[g].strokeCap = Paint.Cap.ROUND
        }

        for (i in 0 until 8) {
            pOff[i] = rnd.nextFloat() * twoPi
            val base = pc(pColor[i])
            val rad = pSize[i] * density
            planetShaders.add(
                RadialGradient(
                    -0.38f * rad, 0f, rad * 1.55f,
                    intArrayOf(mix(base, Color.WHITE, 0.45f), base, mix(base, Color.BLACK, 0.75f)),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            )
        }
        for (i in 0 until beltN) {
            beltR[i] = 0.425f + rnd.nextFloat() * 0.05f
            beltA[i] = rnd.nextFloat() * twoPi
        }
    }

    private val animator = ValueAnimator.ofFloat(0f, twoPi).apply {
        duration = 90000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    fun applyMode(m: Int, d: Boolean) {
        mode = m
        isDarkTheme = d
        rebuild()
        invalidate()
    }

    private fun rebuild() {
        val w = width
        val h = height
        if (w == 0 || h == 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()

        val bg = when {
            mode == 0 && isDarkTheme -> intArrayOf(pc("#000003"), pc("#03020F"), pc("#07041A"))
            mode == 0 -> intArrayOf(pc("#050A2E"), pc("#14093F"), pc("#2A1058"))
            isDarkTheme -> intArrayOf(pc("#000002"), pc("#010108"), pc("#02030F"))
            else -> intArrayOf(pc("#02061F"), pc("#08123A"), pc("#0E1B52"))
        }
        basePaint.shader = LinearGradient(0f, 0f, 0f, hf, bg, null, Shader.TileMode.CLAMP)

        // Milky Way band glow and dust lanes
        val bandH = hf * 0.30f
        val ba = (if (mode == 0) 1f else 0.55f) * (if (isDarkTheme) 0.8f else 1f)
        bandShader = LinearGradient(
            0f, -bandH / 2f, 0f, bandH / 2f,
            intArrayOf(
                Color.argb(0, 150, 170, 255),
                Color.argb((46 * ba).toInt(), 160, 180, 255),
                Color.argb((86 * ba).toInt(), 255, 236, 214),
                Color.argb((46 * ba).toInt(), 160, 180, 255),
                Color.argb(0, 150, 170, 255)
            ),
            floatArrayOf(0f, 0.28f, 0.5f, 0.72f, 1f), Shader.TileMode.CLAMP
        )
        dustBase = wf * 0.22f
        dustShader = RadialGradient(
            0f, 0f, dustBase,
            intArrayOf(Color.argb(120, 0, 0, 0), Color.argb(0, 0, 0, 0)), null, Shader.TileMode.CLAMP
        )

        // Nebula clouds
        val maxWH = maxOf(wf, hf)
        val na = if (isDarkTheme) 0.7f else 1f
        cloudShaders = (0 until cloudCount).map { i ->
            val c = pc(cloudHex[i])
            cloudRad[i] = maxWH * cloudRf[i]
            RadialGradient(
                0f, 0f, cloudRad[i],
                intArrayOf(
                    Color.argb((cloudAlpha[i] * na).toInt(), Color.red(c), Color.green(c), Color.blue(c)),
                    Color.argb(0, Color.red(c), Color.green(c), Color.blue(c))
                ),
                null, Shader.TileMode.CLAMP
            )
        }
        cloudShaders2 = (0 until cloudCount).map { i ->
            val c = pc(cloudHex[i])
            RadialGradient(
                0f, 0f, cloudRad[i] * 0.55f,
                intArrayOf(
                    Color.argb(minOf(255, (cloudAlpha[i] * na * 1.4f).toInt()), Color.red(c), Color.green(c), Color.blue(c)),
                    Color.argb(0, Color.red(c), Color.green(c), Color.blue(c))
                ),
                null, Shader.TileMode.CLAMP
            )
        }

        // Spiral galaxy glow
        galCx = wf * 0.5f
        galCy = hf * 0.68f
        galR = wf * 0.52f
        val k = if (isDarkTheme) 0.85f else 1f
        glowPaint.shader = RadialGradient(
            galCx, galCy, galR * 0.34f,
            intArrayOf(
                Color.argb((235 * k).toInt(), 255, 240, 210),
                Color.argb((120 * k).toInt(), 255, 205, 140),
                Color.argb(0, 255, 160, 90)
            ),
            floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP
        )
        haloPaint.shader = RadialGradient(
            galCx, galCy, galR * 1.05f,
            intArrayOf(
                Color.argb((80 * k).toInt(), 150, 120, 255),
                Color.argb((34 * k).toInt(), 110, 80, 220),
                Color.argb(0, 80, 60, 200)
            ),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        for (g in 0 until 4) gPaints[g].strokeWidth = (if (g == 0) 2.6f else 2.0f) * density

        // Sun
        sunR = wf * 0.075f
        sunCore = RadialGradient(
            0f, 0f, sunR,
            intArrayOf(pc("#FFFFFF"), pc("#FFE9A0"), pc("#FF9A1F")),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        sunCorona = RadialGradient(
            0f, 0f, sunR * 3.6f,
            intArrayOf(Color.argb(210, 255, 180, 70), Color.argb(80, 255, 120, 24), Color.argb(0, 255, 90, 0)),
            floatArrayOf(0.2f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuild()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val frac = phase / twoPi
        canvas.drawRect(0f, 0f, w, h, basePaint)
        if (mode == 0) {
            drawNebulae(canvas, w, h)
            drawBand(canvas, w, h, frac)
            drawStars(canvas, w, h, frac)
            drawSpiral(canvas, w, h)
            drawDistant(canvas, w, h)
        } else {
            drawBand(canvas, w, h, frac)
            drawStars(canvas, w, h, frac)
            drawSolar(canvas, w, h)
        }
        drawMeteors(canvas, w, h, frac)
    }

    private fun drawNebulae(c: Canvas, w: Float, h: Float) {
        for (i in cloudShaders.indices) {
            val kx = (i % 3) + 1
            val ky = ((i + 1) % 3) + 1
            val x = w * (cloudX[i] + 0.05f * sin(phase * kx + i * 1.3f))
            val y = h * (cloudY[i] + 0.04f * cos(phase * ky + i * 2.1f))
            c.save()
            c.translate(x, y)
            shaderPaint.shader = cloudShaders[i]
            c.drawCircle(0f, 0f, cloudRad[i], shaderPaint)
            c.translate(cloudRad[i] * 0.3f, -cloudRad[i] * 0.2f)
            shaderPaint.shader = cloudShaders2[i]
            c.drawCircle(0f, 0f, cloudRad[i] * 0.55f, shaderPaint)
            c.restore()
        }
    }

    private fun drawBand(c: Canvas, w: Float, h: Float, frac: Float) {
        val span = w * 3.2f
        val bandH = h * 0.30f
        c.save()
        c.translate(w * 0.5f, h * 0.40f)
        c.rotate(-32f)
        shaderPaint.shader = bandShader
        c.drawRect(-span / 2f, -bandH / 2f, span / 2f, bandH / 2f, shaderPaint)
        var n0 = 0
        var n1 = 0
        for (i in 0 until bandCount) {
            val x = (((bandX[i] + frac) % 1f) - 0.5f) * span
            val y = bandY[i] * bandH * 0.5f
            if (i % 2 == 0) {
                bandPts[0][n0++] = x
                bandPts[0][n0++] = y
            } else {
                bandPts[1][n1++] = x
                bandPts[1][n1++] = y
            }
        }
        c.drawPoints(bandPts[0], 0, n0, bandPaints[0])
        c.drawPoints(bandPts[1], 0, n1, bandPaints[1])
        shaderPaint.shader = dustShader
        for (i in 0 until dustCount) {
            val x = (((dustX[i] + frac) % 1f) - 0.5f) * span
            val y = dustY[i] * bandH * 0.6f
            c.save()
            c.translate(x, y)
            c.scale(dustS[i], dustS[i] * 0.35f)
            c.drawCircle(0f, 0f, dustBase, shaderPaint)
            c.restore()
        }
        c.restore()
    }

    private fun drawStars(c: Canvas, w: Float, h: Float, frac: Float) {
        for (i in 0 until starCount) {
            val x = starX[i] * w
            val y = ((starY[i] + frac * starLayer[i]) % 1f) * h
            val tw = 0.6f + 0.4f * sin(phase * starTw[i] + starOff[i])
            val r = starSize[i] * density * 0.6f
            val a = (starAlpha[i] * tw).toInt().coerceIn(0, 255)
            if (starBright[i]) {
                fillPaint.color = starColor[i]
                fillPaint.alpha = (a * 0.18f).toInt()
                c.drawCircle(x, y, r * 3.4f, fillPaint)
                linePaint.color = starColor[i]
                linePaint.alpha = (a * 0.55f).toInt()
                linePaint.strokeWidth = 0.8f * density
                c.drawLine(x - r * 7f, y, x + r * 7f, y, linePaint)
                c.drawLine(x, y - r * 7f, x, y + r * 7f, linePaint)
            }
            fillPaint.color = starColor[i]
            fillPaint.alpha = a
            c.drawCircle(x, y, r, fillPaint)
        }
    }

    private fun drawSpiral(c: Canvas, w: Float, h: Float) {
        c.save()
        c.rotate(-24f, galCx, galCy)
        c.drawCircle(galCx, galCy, galR * 1.05f, haloPaint)
        gCnt.fill(0)
        for (i in 0 until dotN) {
            val a = dotT[i] + phase
            val rr = galR * dotR[i]
            val x = galCx + rr * cos(a)
            val y = galCy + rr * sin(a) * dotFlat[i]
            val g = dotGrp[i]
            val arr = gPts[g]
            arr[gCnt[g]++] = x
            arr[gCnt[g]++] = y
        }
        for (g in 0 until 4) c.drawPoints(gPts[g], 0, gCnt[g], gPaints[g])
        c.drawCircle(galCx, galCy, galR * 0.34f, glowPaint)
        c.restore()
    }

    private fun drawDistant(c: Canvas, w: Float, h: Float) {
        for (i in 0 until 4) {
            c.save()
            c.translate(w * dgX[i], h * dgY[i])
            c.rotate(dgRot[i])
            c.scale(dgSize[i], dgSize[i] * 0.4f)
            shaderPaint.shader = if (i % 2 == 0) distantWarm else distantCool
            c.drawCircle(0f, 0f, distantR, shaderPaint)
            c.restore()
        }
    }

    private fun drawSolar(c: Canvas, w: Float, h: Float) {
        val cx = w * 0.5f
        val cy = h * 0.52f
        c.save()
        c.rotate(-16f, cx, cy)

        // orbits
        linePaint.color = Color.WHITE
        linePaint.alpha = if (isDarkTheme) 30 else 45
        linePaint.strokeWidth = 0.8f * density
        for (i in 0 until 8) {
            val rx = w * pOrbit[i]
            rect.set(cx - rx, cy - rx * 0.40f, cx + rx, cy + rx * 0.40f)
            c.drawOval(rect, linePaint)
        }

        // asteroid belt
        val bs = phase * 5f
        beltPaint.strokeWidth = 1.6f * density
        for (i in 0 until beltN) {
            val a = beltA[i] + bs
            val rr = w * beltR[i]
            beltPts[i * 2] = cx + rr * cos(a)
            beltPts[i * 2 + 1] = cy + rr * 0.40f * sin(a)
        }
        c.drawPoints(beltPts, 0, beltN * 2, beltPaint)

        // planets behind the sun, then the sun, then planets in front
        for (i in 0 until 8) {
            if (sin(pOff[i] + phase * pK[i]) < 0f) drawPlanet(c, i, cx, cy, w)
        }
        val pulse = 1f + 0.04f * sin(phase * 8f)
        c.save()
        c.translate(cx, cy)
        c.scale(pulse, pulse)
        shaderPaint.shader = sunCorona
        c.drawCircle(0f, 0f, sunR * 3.6f, shaderPaint)
        shaderPaint.shader = sunCore
        c.drawCircle(0f, 0f, sunR, shaderPaint)
        c.restore()
        for (i in 0 until 8) {
            if (sin(pOff[i] + phase * pK[i]) >= 0f) drawPlanet(c, i, cx, cy, w)
        }
        c.restore()
    }

    private fun drawPlanet(c: Canvas, i: Int, cx: Float, cy: Float, w: Float) {
        val a = pOff[i] + phase * pK[i]
        val sa = sin(a)
        val rx = w * pOrbit[i]
        val px = cx + rx * cos(a)
        val py = cy + rx * 0.40f * sa
        val s = 1f + 0.14f * sa
        val base = pSize[i] * density
        val r = base * s
        val away = Math.toDegrees(Math.atan2((py - cy).toDouble(), (px - cx).toDouble())).toFloat()

        if (i == 5) {
            c.save()
            c.translate(px, py)
            c.rotate(-18f)
            rect.set(-2.2f * r, -0.8f * r, 2.2f * r, 0.8f * r)
            ringPaint.strokeWidth = r * 0.5f
            c.drawArc(rect, 180f, 180f, false, ringPaint)
            c.restore()
        }
        if (i == 2) {
            fillPaint.color = pc("#6AA8FF")
            fillPaint.alpha = 55
            c.drawCircle(px, py, r * 1.35f, fillPaint)
        }
        c.save()
        c.translate(px, py)
        c.rotate(away)
        c.scale(s, s)
        shaderPaint.shader = planetShaders[i]
        c.drawCircle(0f, 0f, base, shaderPaint)
        c.restore()
        if (i == 5) {
            c.save()
            c.translate(px, py)
            c.rotate(-18f)
            rect.set(-2.2f * r, -0.8f * r, 2.2f * r, 0.8f * r)
            ringPaint.strokeWidth = r * 0.5f
            c.drawArc(rect, 0f, 180f, false, ringPaint)
            c.restore()
        }
        if (i == 2) {
            val ma = phase * 36f
            fillPaint.color = pc("#CFCFCF")
            fillPaint.alpha = 230
            c.drawCircle(px + 11f * density * cos(ma), py + 5f * density * sin(ma), 1.8f * density * s, fillPaint)
        }
    }

    private fun drawMeteors(c: Canvas, w: Float, h: Float, frac: Float) {
        for (m in 0 until 8) {
            val start = (m / 8f + 0.02f * (m % 3)) % 1f
            val t = (frac - start + 1f) % 1f
            if (t < 0.02f) {
                val p = t / 0.02f
                val x0 = w * (0.15f + 0.7f * (((m * 37) % 10) / 10f))
                val y0 = h * (0.05f + 0.4f * (((m * 53) % 10) / 10f))
                val dx = -w * 0.28f
                val dy = h * 0.12f
                val hx = x0 + dx * p
                val hy = y0 + dy * p
                val fade = sin(p * PI.toFloat())
                for (j in 0 until 6) {
                    val f0 = j / 6f
                    val f1 = (j + 1) / 6f
                    linePaint.color = Color.WHITE
                    linePaint.alpha = (fade * 255f * (1f - f0)).toInt().coerceIn(0, 255)
                    linePaint.strokeWidth = (2.6f - 1.6f * f0) * density
                    c.drawLine(
                        hx - dx * 0.35f * f1, hy - dy * 0.35f * f1,
                        hx - dx * 0.35f * f0, hy - dy * 0.35f * f0, linePaint
                    )
                }
                fillPaint.color = Color.WHITE
                fillPaint.alpha = (fade * 255f).toInt().coerceIn(0, 255)
                c.drawCircle(hx, hy, 2f * density, fillPaint)
            }
        }
    }
}
