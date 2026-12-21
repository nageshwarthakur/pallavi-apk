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
import android.app.Service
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
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import android.text.TextUtils
import android.text.format.Formatter
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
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
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.URL
import java.net.URLConnection
import java.net.URLEncoder
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class DlFile(val id: Long, val name: String, val size: Long, val mime: String)

data class SearchItem(val id: String, val title: String, val channel: String, val duration: String) {
    val url: String get() = "https://www.youtube.com/watch?v=$id"
}

/** WebView that keeps playing when the app goes to the background (if keepAlive is on). */
class PallaviWebView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    WebView(context, attrs) {
    var keepAlive = false
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (keepAlive) View.VISIBLE else visibility)
    }
}

/** Foreground service that keeps the app alive for background play. */
class PlaybackService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channelId = "pallavi_playback"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Background play", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("Pallavi")
            .setContentText("Background play is on")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1, notification)
        }
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pallavi:playback")
            wl.acquire(4 * 60 * 60 * 1000L)
            wakeLock = wl
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }
}

class MainActivity : Activity() {

    private val creditName = "Nageshwar_\uAA04"
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private val sites = listOf(
        "YouTube" to "https://m.youtube.com",
        "Google" to "https://www.google.com",
        "Instagram" to "https://www.instagram.com",
        "Facebook" to "https://m.facebook.com",
        "X" to "https://x.com",
        "TikTok" to "https://www.tiktok.com",
        "Vimeo" to "https://vimeo.com",
        "Reddit" to "https://www.reddit.com",
        "Dailymotion" to "https://www.dailymotion.com",
        "Twitch" to "https://m.twitch.tv",
        "Wikipedia" to "https://www.wikipedia.org"
    )
    private val labels = arrayOf(
        "Best available (up to 8K)", "8K (4320p)", "4K (2160p)", "1440p",
        "1080p", "720p", "480p", "360p", "Audio only (MP3)"
    )
    private val heights = intArrayOf(0, 4320, 2160, 1440, 1080, 720, 480, 360, 0)
    private val desktopUa =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private lateinit var prefs: SharedPreferences
    private lateinit var galaxy: GalaxyBackgroundView
    private lateinit var linkBox: EditText
    private lateinit var quality: Spinner
    private lateinit var button: Button
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView
    private lateinit var panels: List<View>
    private lateinit var tabs: List<TextView>
    private lateinit var bottomBar: View
    private lateinit var web: PallaviWebView
    private lateinit var searchBox: EditText
    private lateinit var goBtn: Button
    private lateinit var btnBack: Button
    private lateinit var btnFwd: Button
    private lateinit var btnReload: Button
    private lateinit var btnDesktop: Button
    private lateinit var qualityBrowse: Spinner
    private lateinit var qualitySearch: Spinner
    private lateinit var spinners: List<Spinner>
    private lateinit var queryBox: EditText
    private lateinit var queryBtn: Button
    private lateinit var barSearch: ProgressBar
    private lateinit var resultList: ListView
    private lateinit var searchHint: TextView
    private lateinit var searchStatus: TextView
    private lateinit var resultAdapter: ArrayAdapter<SearchItem>
    private lateinit var downloadNowBtn: Button
    private lateinit var browseStatus: TextView
    private lateinit var darkSwitch: Switch
    private lateinit var bgSwitch: Switch
    private lateinit var fileList: ListView
    private lateinit var emptyText: TextView
    private lateinit var fileAdapter: ArrayAdapter<DlFile>

    private val chips = ArrayList<TextView>()
    private val files = ArrayList<DlFile>()
    private val results = ArrayList<SearchItem>()
    private val thumbCache = ConcurrentHashMap<String, Bitmap>()
    private var searching = false
    private var dark = false
    private var desktopMode = false
    private var defaultUa = ""
    private var currentTab = 0
    private var askedPermission = false
    private var ready = false
    private var busy = false
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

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
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("pallavi", MODE_PRIVATE)
        val systemDark =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        dark = prefs.getBoolean("dark", true)

        window.statusBarColor = Color.TRANSPARENT
        galaxy = GalaxyBackgroundView(this)
        val root = findViewById<ViewGroup>(android.R.id.content)
        root.addView(galaxy, 0, ViewGroup.LayoutParams(MATCH, MATCH))

        linkBox = findViewById(R.id.linkBox)
        quality = findViewById(R.id.quality)
        button = findViewById(R.id.button)
        bar = findViewById(R.id.bar)
        status = findViewById(R.id.status)
        bottomBar = findViewById(R.id.bottomBar)
        web = findViewById(R.id.web)
        searchBox = findViewById(R.id.searchBox)
        goBtn = findViewById(R.id.goBtn)
        btnBack = findViewById(R.id.btnBack)
        btnFwd = findViewById(R.id.btnFwd)
        btnReload = findViewById(R.id.btnReload)
        btnDesktop = findViewById(R.id.btnDesktop)
        qualityBrowse = findViewById(R.id.qualityBrowse)
        qualitySearch = findViewById(R.id.qualitySearch)
        queryBox = findViewById(R.id.queryBox)
        queryBtn = findViewById(R.id.queryBtn)
        barSearch = findViewById(R.id.barSearch)
        resultList = findViewById(R.id.resultList)
        searchHint = findViewById(R.id.searchHint)
        searchStatus = findViewById(R.id.searchStatus)
        downloadNowBtn = findViewById(R.id.downloadNowBtn)
        browseStatus = findViewById(R.id.browseStatus)
        darkSwitch = findViewById(R.id.darkSwitch)
        bgSwitch = findViewById(R.id.bgSwitch)
        fileList = findViewById(R.id.fileList)
        emptyText = findViewById(R.id.emptyText)

        panels = listOf<View>(
            findViewById<View>(R.id.panelSearch),
            findViewById<View>(R.id.panelDownload),
            findViewById<View>(R.id.panelBrowse),
            findViewById<View>(R.id.panelFiles),
            findViewById<View>(R.id.panelSettings)
        )
        tabs = listOf(
            findViewById<TextView>(R.id.tabSearch),
            findViewById<TextView>(R.id.tabDownload),
            findViewById<TextView>(R.id.tabBrowse),
            findViewById<TextView>(R.id.tabFiles),
            findViewById<TextView>(R.id.tabSettings)
        )
        findViewById<TextView>(R.id.creditFooter).text = "Pallavi Created by $creditName"
        findViewById<TextView>(R.id.aboutText).text = "Pallavi Created by $creditName\nVersion 1.0"

        // Quality spinners (kept in sync)
        spinners = listOf(quality, qualityBrowse, qualitySearch)
        for (sp in spinners) {
            sp.adapter = qualityAdapter()
            sp.backgroundTintList = ColorStateList.valueOf(Color.WHITE)
            sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    for (o in spinners) {
                        if (o.selectedItemPosition != position) o.setSelection(position)
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        // Tabs
        for (i in tabs.indices) {
            tabs[i].setOnClickListener { selectTab(i) }
        }

        // Quick site chips
        val siteRow = findViewById<LinearLayout>(R.id.siteRow)
        for ((siteName, siteUrl) in sites) {
            val chip = TextView(this)
            chip.text = siteName
            chip.textSize = 13f
            chip.setTextColor(Color.WHITE)
            chip.setOnClickListener { web.loadUrl(siteUrl) }
            val lp = LinearLayout.LayoutParams(WRAP, WRAP)
            lp.setMargins(0, 0, dpi(6), 0)
            siteRow.addView(chip, lp)
            chips.add(chip)
        }

        setupBrowser()

        // Files
        fileAdapter = object : ArrayAdapter<DlFile>(this@MainActivity, android.R.layout.simple_list_item_2, files) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = convertView ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
                val f = getItem(position)!!
                val t1 = v.findViewById<TextView>(android.R.id.text1)
                val t2 = v.findViewById<TextView>(android.R.id.text2)
                t1.text = f.name
                t1.maxLines = 2
                t1.setTextColor(Color.WHITE)
                t2.text = Formatter.formatShortFileSize(context, f.size)
                t2.setTextColor(Color.parseColor("#CCFFFFFF"))
                return v
            }
        }
        fileList.adapter = fileAdapter
        fileList.setOnItemClickListener { _, _, pos, _ -> openFile(files[pos]) }
        fileList.setOnItemLongClickListener { _, _, pos, _ ->
            confirmDelete(files[pos])
            true
        }

        // Search tab
        resultAdapter = object : ArrayAdapter<SearchItem>(this@MainActivity, 0, results) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = getItem(position)!!
                val ctx = this@MainActivity
                val row = LinearLayout(ctx)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(dpi(8), dpi(8), dpi(8), dpi(8))
                val img = ImageView(ctx)
                img.scaleType = ImageView.ScaleType.CENTER_CROP
                img.setBackgroundColor(Color.parseColor("#33FFFFFF"))
                row.addView(img, LinearLayout.LayoutParams(dpi(128), dpi(72)))
                loadThumb(item.id, img)
                val col = LinearLayout(ctx)
                col.orientation = LinearLayout.VERTICAL
                col.setPadding(dpi(10), 0, dpi(6), 0)
                val t = TextView(ctx)
                t.text = item.title
                t.textSize = 14f
                t.setTextColor(Color.WHITE)
                t.maxLines = 2
                t.ellipsize = TextUtils.TruncateAt.END
                val m = TextView(ctx)
                m.text = listOf(item.channel, item.duration).filter { it.isNotEmpty() }.joinToString("  |  ")
                m.textSize = 12f
                m.setTextColor(Color.parseColor("#CCFFFFFF"))
                m.maxLines = 1
                col.addView(t)
                col.addView(m)
                row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
                val b = Button(ctx)
                b.text = "Download"
                b.textSize = 11f
                b.setTextColor(Color.WHITE)
                b.background = glass(12, "#44FFFFFF", "#88FFFFFF")
                b.setPadding(dpi(10), dpi(8), dpi(10), dpi(8))
                b.isFocusable = false
                b.setOnClickListener { startDownload(item.url) }
                row.addView(b, LinearLayout.LayoutParams(WRAP, WRAP))
                row.setOnClickListener { watch(item) }
                return row
            }
        }
        resultList.adapter = resultAdapter
        queryBtn.setOnClickListener { doSearch() }
        queryBox.setOnEditorActionListener { _, _, _ ->
            doSearch()
            true
        }

        // Settings
        darkSwitch.isChecked = dark
        darkSwitch.setOnCheckedChangeListener { _, checked ->
            dark = checked
            prefs.edit().putBoolean("dark", checked).apply()
            applyTheme()
        }
        val bgOn = prefs.getBoolean("bg", false)
        bgSwitch.isChecked = bgOn
        web.keepAlive = bgOn
        if (bgOn) startBackground()
        bgSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("bg", checked).apply()
            web.keepAlive = checked
            if (checked) startBackground() else stopService(Intent(this, PlaybackService::class.java))
        }

        button.setOnClickListener { startDownload() }
        downloadNowBtn.setOnClickListener {
            val u = web.url ?: ""
            if (u.startsWith("http")) {
                startDownload(u)
            } else {
                Toast.makeText(this, "Open a video page first", Toast.LENGTH_SHORT).show()
            }
        }

        applyTheme()
        selectTab(0)
        handleIntent(intent)
        showSplash(root)

        // Engine setup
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
            runOnUiThread { setStatus("Updating yt-dlp (10-30 seconds)...") }
            try {
                YoutubeDL.getInstance().updateYoutubeDL(application, YoutubeDL.UpdateChannel.NIGHTLY)
            } catch (e: Exception) {
                // bundled version will be used
            }
            runOnUiThread {
                ready = true
                updateButtons()
                setStatus("Ready. Search for a video or paste a link.")
            }
        }.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        if (i.action == Intent.ACTION_SEND) {
            val t = i.getStringExtra(Intent.EXTRA_TEXT)
            if (t != null) {
                linkBox.setText(extractUrl(t))
                selectTab(1)
            }
        } else if (i.action == Intent.ACTION_VIEW) {
            val u = i.dataString
            if (u != null && u.startsWith("http")) {
                selectTab(2)
                web.loadUrl(u)
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) stopService(Intent(this, PlaybackService::class.java))
        super.onDestroy()
    }

    // ---------- Theme ----------

    private fun applyTheme() {
        galaxy.applyDark(dark)
        window.setBackgroundDrawable(ColorDrawable(Color.parseColor(if (dark) "#000004" else "#0B0F3B")))
        window.navigationBarColor = Color.parseColor(if (dark) "#04021A" else "#2A0B6B")
        bottomBar.setBackgroundColor(Color.parseColor(if (dark) "#66000000" else "#33000000"))
        val fill = if (dark) "#22FFFFFF" else "#33FFFFFF"
        val stroke = if (dark) "#44FFFFFF" else "#66FFFFFF"
        val bFill = if (dark) "#33FFFFFF" else "#44FFFFFF"
        val bStroke = if (dark) "#55FFFFFF" else "#88FFFFFF"
        for (box in listOf(linkBox, searchBox, queryBox)) {
            box.background = glass(16, fill, stroke)
            box.setPadding(dpi(14), dpi(10), dpi(14), dpi(10))
            box.setTextColor(Color.WHITE)
            box.setHintTextColor(Color.parseColor("#CCFFFFFF"))
        }
        for (b in listOf(button, goBtn, queryBtn, downloadNowBtn, btnBack, btnFwd, btnReload, btnDesktop)) {
            b.background = glass(14, bFill, bStroke)
            b.setPadding(dpi(10), dpi(10), dpi(10), dpi(10))
            b.setTextColor(Color.WHITE)
        }
        for (c in chips) {
            c.background = glass(16, fill, stroke)
            c.setPadding(dpi(14), dpi(8), dpi(14), dpi(8))
        }
        bar.progressTintList = ColorStateList.valueOf(Color.WHITE)
        bar.progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))
        barSearch.progressTintList = ColorStateList.valueOf(Color.WHITE)
        barSearch.progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))
        web.setBackgroundColor(if (dark) Color.BLACK else Color.WHITE)
        styleTabs()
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

    private fun selectTab(i: Int) {
        currentTab = i
        for (k in panels.indices) {
            panels[k].visibility = if (k == i) View.VISIBLE else View.GONE
        }
        styleTabs()
        if (i == 3) {
            refreshFiles()
            if (!hasMediaPermission() && !askedPermission) {
                askedPermission = true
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

    private fun linkSpinners(a: Spinner, b: Spinner) {
        a.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (b.selectedItemPosition != position) b.setSelection(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setStatus(t: String) {
        status.text = t
        browseStatus.text = t
        searchStatus.text = t
    }

    private fun updateButtons() {
        val on = ready && !busy
        button.isEnabled = on
        downloadNowBtn.isEnabled = on
    }

    // ---------- Splash ----------

    private fun showSplash(root: ViewGroup) {
        val splash = FrameLayout(this)
        val bg = GalaxyBackgroundView(this)
        bg.applyDark(dark)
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

    // ---------- Browser ----------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupBrowser() {
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        defaultUa = s.userAgentString
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return false
                return !(u.startsWith("http://") || u.startsWith("https://"))
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null && !searchBox.hasFocus()) searchBox.setText(url)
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

        btnBack.setOnClickListener { if (web.canGoBack()) web.goBack() }
        btnFwd.setOnClickListener { if (web.canGoForward()) web.goForward() }
        btnReload.setOnClickListener { web.reload() }
        btnDesktop.setOnClickListener {
            desktopMode = !desktopMode
            val ws = web.settings
            if (desktopMode) {
                ws.userAgentString = desktopUa
                ws.useWideViewPort = true
                ws.loadWithOverviewMode = true
            } else {
                ws.userAgentString = defaultUa
            }
            btnDesktop.text = if (desktopMode) "Mobile site" else "Desktop site"
            web.reload()
        }
        goBtn.setOnClickListener { goSearch() }
        searchBox.setOnEditorActionListener { _, _, _ ->
            goSearch()
            true
        }
        web.loadUrl("https://m.youtube.com")
    }

    private fun hideCustomView() {
        val v = customView ?: return
        (v.parent as? ViewGroup)?.removeView(v)
        customView = null
        customCallback?.onCustomViewHidden()
        customCallback = null
    }

    private fun goSearch() {
        val q = searchBox.text.toString().trim()
        if (q.isEmpty()) return
        val host = Uri.parse(web.url ?: "").host ?: ""
        val target = when {
            q.startsWith("http://") || q.startsWith("https://") -> q
            q.contains(".") && !q.contains(" ") -> "https://$q"
            host.contains("youtube.com") -> "https://m.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8")
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(q, "UTF-8")
        }
        web.loadUrl(target)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(searchBox.windowToken, 0)
        searchBox.clearFocus()
    }

    // Direct file links (pdf, zip, mp4, apk...) opened in the browser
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
        if (customView != null) {
            hideCustomView()
        } else if (currentTab == 2 && web.canGoBack()) {
            web.goBack()
        } else if (currentTab != 0) {
            selectTab(0)
        } else {
            super.onBackPressed()
        }
    }

    // ---------- Search ----------

    private fun hideKeyboard(v: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun watch(item: SearchItem) {
        selectTab(2)
        web.loadUrl("https://m.youtube.com/watch?v=" + item.id)
    }

    private fun doSearch() {
        val q = queryBox.text.toString().trim()
        if (q.isEmpty()) return
        hideKeyboard(queryBox)
        if (q.startsWith("http://") || q.startsWith("https://")) {
            startDownload(q)
            return
        }
        if (!ready) {
            setStatus("Please wait, getting ready...")
            return
        }
        if (searching) return
        searching = true
        queryBtn.isEnabled = false
        searchHint.visibility = View.GONE
        setStatus("Searching...")
        Thread {
            var found: List<SearchItem> = emptyList()
            var err = ""
            for (attempt in 0..1) {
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
                queryBtn.isEnabled = true
                if (found.isNotEmpty()) {
                    results.clear()
                    results.addAll(found)
                    resultAdapter.notifyDataSetChanged()
                    setStatus("Found " + found.size + " results. Tap Download on any video.")
                } else {
                    setStatus(if (err.isNotEmpty()) "Search error: " + err else "No results found")
                }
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

    private fun loadThumb(id: String, iv: ImageView) {
        iv.tag = id
        val cached = thumbCache[id]
        if (cached != null) {
            iv.setImageBitmap(cached)
            return
        }
        Thread {
            try {
                val conn = URL("https://i.ytimg.com/vi/" + id + "/mqdefault.jpg").openConnection()
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                val bmp = conn.getInputStream().use { BitmapFactory.decodeStream(it) }
                if (bmp != null) {
                    thumbCache[id] = bmp
                    runOnUiThread { if (iv.tag == id) iv.setImageBitmap(bmp) }
                }
            } catch (e: Exception) {
                // thumbnail stays empty
            }
        }.start()
    }

    // ---------- Background play ----------

    private fun startBackground() {
        try {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            }
            startForegroundService(Intent(this, PlaybackService::class.java))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not start background play", Toast.LENGTH_LONG).show()
        }
    }

    // ---------- Files ----------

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
        files.clear()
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
                    files.add(
                        DlFile(
                            c.getLong(iId),
                            c.getString(iName) ?: "file",
                            c.getLong(iSize),
                            c.getString(iMime) ?: "*/*"
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // list stays empty
        }
        fileAdapter.notifyDataSetChanged()
        emptyText.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun openFile(f: DlFile) {
        val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, f.id)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, f.mime)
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
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, f.id)
                    contentResolver.delete(uri, null, null)
                    refreshFiles()
                } catch (e: Exception) {
                    Toast.makeText(this, "Could not delete this file", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Download ----------

    private fun extractUrl(text: String): String {
        val m = Regex("https?://\\S+").find(text)
        return (m?.value ?: text).trim()
    }

    private fun buildRequest(url: String, tmp: File, choice: Int, attempt: Int): YoutubeDLRequest {
        val req = YoutubeDLRequest(url)
        req.addOption("--no-playlist")
        req.addOption("--retries", "3")
        req.addOption("--socket-timeout", "30")
        req.addOption("-o", tmp.absolutePath + "/%(title).80s.%(ext)s")

        if (attempt >= 1) {
            req.addOption("--extractor-args", "youtube:player_client=tv,android_vr")
        }

        if (choice == labels.size - 1) {
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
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

    private fun startDownload(urlArg: String? = null) {
        if (busy) {
            Toast.makeText(this, "A download is already running", Toast.LENGTH_SHORT).show()
            return
        }
        if (!ready) {
            setStatus("Please wait, getting ready...")
            return
        }
        val url = extractUrl(urlArg ?: linkBox.text.toString())
        if (!url.startsWith("http")) {
            setStatus("Please enter a valid link")
            return
        }
        if (urlArg != null) linkBox.setText(url)
        val tmp = File(getExternalFilesDir(null), "tmp")
        val choice = quality.selectedItemPosition

        busy = true
        updateButtons()
        bar.progress = 0
        barSearch.progress = 0
        setStatus("Starting download...")
        if (!bgSwitch.isChecked) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        Thread {
            var lastError = "Unknown error"
            var done = false
            for (attempt in 0..2) {
                try {
                    tmp.deleteRecursively()
                    tmp.mkdirs()
                    if (attempt > 0) {
                        runOnUiThread { setStatus("Trying another method (${attempt + 1}/3)...") }
                    }
                    val req = buildRequest(url, tmp, choice, attempt)
                    YoutubeDL.getInstance().execute(req) { progress, _, _ ->
                        runOnUiThread {
                            val p = progress.toInt().coerceIn(0, 100)
                            bar.progress = p
                            barSearch.progress = p
                            setStatus("Downloading: $p%")
                        }
                    }
                    val found = tmp.listFiles()
                        ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                        ?: emptyList()
                    if (found.isEmpty()) throw Exception("No file was downloaded")
                    runOnUiThread { setStatus("Saving file...") }
                    found.forEach {
                        saveToDownloads(it)
                        it.delete()
                    }
                    done = true
                    break
                } catch (e: Exception) {
                    val msg = e.message ?: "Unknown error"
                    lastError = msg.lines().lastOrNull { it.startsWith("ERROR") } ?: msg.take(300)
                }
            }
            runOnUiThread {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                busy = false
                updateButtons()
                if (done) {
                    bar.progress = 100
                    barSearch.progress = 100
                    setStatus("Done! Find it in the Files tab (Downloads / Pallavi).")
                    refreshFiles()
                } else {
                    setStatus("Error: $lastError")
                }
            }
        }.start()
    }

    private fun saveToDownloads(file: File) {
        val mime = URLConnection.guessContentTypeFromName(file.name) ?: when {
            file.name.endsWith(".mkv") -> "video/x-matroska"
            file.name.endsWith(".mp3") -> "audio/mpeg"
            else -> "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Pallavi")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
        contentResolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { it.copyTo(out) }
        }
    }
}

/** Animated galaxy: deep-space gradient, drifting nebula, twinkling stars, rotating spiral galaxy, shooting stars. */
class GalaxyBackgroundView(context: Context) : View(context) {

    private val twoPi = (2.0 * PI).toFloat()
    private val density = context.resources.displayMetrics.density
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val meteorPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaints = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }

    private val starCount = 150
    private val starX = FloatArray(starCount)
    private val starY = FloatArray(starCount)
    private val starSize = FloatArray(starCount)
    private val starLayer = IntArray(starCount)
    private val starTw = IntArray(starCount)
    private val starOff = FloatArray(starCount)
    private val starAlpha = IntArray(starCount)
    private val starColor = IntArray(starCount)

    private val dotN = 360
    private val dotR = FloatArray(dotN)
    private val dotT = FloatArray(dotN)
    private val pts = Array(3) { FloatArray(dotN / 3 * 2) }

    private var phase = 0f
    private var isDarkTheme = true
    private var blobR = 0f
    private var blobShaders: List<RadialGradient> = emptyList()

    init {
        val rnd = Random(7)
        for (i in 0 until starCount) {
            starX[i] = rnd.nextFloat()
            starY[i] = rnd.nextFloat()
            starSize[i] = 0.6f + rnd.nextFloat() * 1.8f
            starLayer[i] = 1 + rnd.nextInt(3)
            starTw[i] = 20 + rnd.nextInt(21)
            starOff[i] = rnd.nextFloat() * twoPi
            starAlpha[i] = 110 + rnd.nextInt(146)
            starColor[i] = when (rnd.nextInt(5)) {
                0 -> Color.parseColor("#BBD0FF")
                1 -> Color.parseColor("#FFD6E8")
                else -> Color.WHITE
            }
        }
        for (i in 0 until dotN) {
            val arm = i % 2
            val t = (i / 2) / (dotN / 2f)
            dotR[i] = 0.06f + 0.94f * Math.pow(t.toDouble(), 0.85).toFloat() + (rnd.nextFloat() - 0.5f) * 0.05f
            dotT[i] = arm * PI.toFloat() + t * 5.2f + (rnd.nextFloat() - 0.5f) * 0.35f
        }
        val dotColors = intArrayOf(Color.parseColor("#E8EEFF"), Color.parseColor("#FFC8E6"), Color.parseColor("#C7B8FF"))
        val dotAlpha = intArrayOf(220, 150, 90)
        for (g in 0 until 3) {
            dotPaints[g].color = dotColors[g]
            dotPaints[g].alpha = dotAlpha[g]
            dotPaints[g].strokeCap = Paint.Cap.ROUND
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

    private fun pc(hex: String): Int = Color.parseColor(hex)

    fun applyDark(d: Boolean) {
        isDarkTheme = d
        rebuild()
        invalidate()
    }

    private fun rebuild() {
        val w = width
        val h = height
        if (w == 0 || h == 0) return
        val bg = if (isDarkTheme) {
            intArrayOf(pc("#000004"), pc("#04021A"), pc("#0A0524"))
        } else {
            intArrayOf(pc("#0B0F3B"), pc("#2A0B6B"), pc("#5B1A8F"))
        }
        basePaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), bg, null, Shader.TileMode.CLAMP)

        blobR = maxOf(w, h) * 0.42f
        val cols = if (isDarkTheme) listOf("#3A0CA3", "#7209B7", "#0B3D91", "#F72585")
        else listOf("#4CC9F0", "#F72585", "#B5179E", "#7209B7")
        val alphas = if (isDarkTheme) intArrayOf(100, 80, 90, 45) else intArrayOf(120, 110, 130, 120)
        blobShaders = cols.mapIndexed { i, hex ->
            val c = pc(hex)
            RadialGradient(
                0f, 0f, blobR,
                intArrayOf(
                    Color.argb(alphas[i], Color.red(c), Color.green(c), Color.blue(c)),
                    Color.argb(0, Color.red(c), Color.green(c), Color.blue(c))
                ),
                null, Shader.TileMode.CLAMP
            )
        }

        val cx = w * 0.5f
        val cy = h * 0.62f
        val gR = w * 0.55f
        val k = if (isDarkTheme) 0.85f else 1f
        glowPaint.shader = RadialGradient(
            cx, cy, gR * 0.30f,
            intArrayOf(Color.argb((230 * k).toInt(), 255, 244, 224), Color.argb((110 * k).toInt(), 249, 168, 212), 0),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        haloPaint.shader = RadialGradient(
            cx, cy, gR,
            intArrayOf(Color.argb((70 * k).toInt(), 150, 100, 255), Color.argb((25 * k).toInt(), 90, 60, 200), 0),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        for (g in 0 until 3) dotPaints[g].strokeWidth = 2.2f * density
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

        // Nebula clouds
        for (i in blobShaders.indices) {
            val kx = (i % 3) + 1
            val ky = ((i + 1) % 3) + 1
            val x = w * (0.5f + 0.38f * sin(phase * kx + i * 1.7f))
            val y = h * (0.5f + 0.38f * cos(phase * ky + i * 2.3f))
            blobPaint.shader = blobShaders[i]
            canvas.save()
            canvas.translate(x, y)
            canvas.drawCircle(0f, 0f, blobR, blobPaint)
            canvas.restore()
        }

        // Twinkling, drifting stars
        for (i in 0 until starCount) {
            val x = starX[i] * w
            val y = ((starY[i] + frac * starLayer[i]) % 1f) * h
            val twinkle = 0.55f + 0.45f * sin(phase * starTw[i] + starOff[i])
            starPaint.color = starColor[i]
            starPaint.alpha = (starAlpha[i] * twinkle).toInt().coerceIn(0, 255)
            canvas.drawCircle(x, y, starSize[i] * density, starPaint)
        }

        // Rotating spiral galaxy
        val cx = w * 0.5f
        val cy = h * 0.62f
        val gR = w * 0.55f
        canvas.save()
        canvas.rotate(-22f, cx, cy)
        canvas.drawCircle(cx, cy, gR, haloPaint)
        val ang = phase * 3f
        var c0 = 0
        var c1 = 0
        var c2 = 0
        for (i in 0 until dotN) {
            val a = dotT[i] + ang
            val x = cx + gR * dotR[i] * cos(a)
            val y = cy + gR * dotR[i] * sin(a) * 0.38f
            when (i % 3) {
                0 -> {
                    pts[0][c0++] = x
                    pts[0][c0++] = y
                }
                1 -> {
                    pts[1][c1++] = x
                    pts[1][c1++] = y
                }
                else -> {
                    pts[2][c2++] = x
                    pts[2][c2++] = y
                }
            }
        }
        for (g in 0 until 3) canvas.drawPoints(pts[g], 0, dotN / 3 * 2, dotPaints[g])
        canvas.drawCircle(cx, cy, gR * 0.30f, glowPaint)
        canvas.restore()

        // Shooting stars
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
                val tx = hx - dx * 0.35f
                val ty = hy - dy * 0.35f
                meteorPaint.color = Color.WHITE
                meteorPaint.alpha = (sin(p * PI.toFloat()) * 255f).toInt().coerceIn(0, 255)
                meteorPaint.strokeWidth = 2.5f * density
                canvas.drawLine(tx, ty, hx, hy, meteorPaint)
            }
        }
    }
}
