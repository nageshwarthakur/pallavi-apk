package com.pallavi.app

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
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
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.URLConnection
import java.net.URLEncoder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class DlFile(val id: Long, val name: String, val size: Long, val mime: String)

class MainActivity : Activity() {

    private lateinit var linkBox: EditText
    private lateinit var quality: Spinner
    private lateinit var button: Button
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView

    private lateinit var panels: List<View>
    private lateinit var tabs: List<TextView>
    private lateinit var web: WebView
    private lateinit var searchBox: EditText
    private lateinit var fileList: ListView
    private lateinit var emptyText: TextView
    private lateinit var fileAdapter: ArrayAdapter<DlFile>

    private val files = ArrayList<DlFile>()
    private var currentTab = 0
    private var askedPermission = false

    private val labels = arrayOf(
        "Best available (8K tak)", "8K (4320p)", "4K (2160p)", "2K (1440p)",
        "1080p", "720p", "480p", "360p", "Sirf audio (MP3)"
    )
    private val heights = intArrayOf(0, 4320, 2160, 1440, 1080, 720, 480, 360, 0)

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

        // Liquid background (sabse peeche)
        window.setBackgroundDrawable(ColorDrawable(Color.parseColor("#3A0CA3")))
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.parseColor("#7209B7")
        val root = findViewById<ViewGroup>(android.R.id.content)
        root.addView(
            LiquidBackgroundView(this), 0,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        linkBox = findViewById(R.id.linkBox)
        quality = findViewById(R.id.quality)
        button = findViewById(R.id.button)
        bar = findViewById(R.id.bar)
        status = findViewById(R.id.status)
        searchBox = findViewById(R.id.searchBox)
        web = findViewById(R.id.web)
        fileList = findViewById(R.id.fileList)
        emptyText = findViewById(R.id.emptyText)
        val goBtn = findViewById<Button>(R.id.goBtn)
        val grabBtn = findViewById<Button>(R.id.grabBtn)

        panels = listOf<View>(
            findViewById<View>(R.id.panelDownload),
            findViewById<View>(R.id.panelBrowse),
            findViewById<View>(R.id.panelFiles)
        )
        tabs = listOf(
            findViewById<TextView>(R.id.tabDownload),
            findViewById<TextView>(R.id.tabBrowse),
            findViewById<TextView>(R.id.tabFiles)
        )

        // Glass style
        for (box in listOf(linkBox, searchBox)) {
            box.background = glass(16, "#33FFFFFF", "#66FFFFFF")
            box.setPadding(dpi(16), dpi(12), dpi(16), dpi(12))
            box.setTextColor(Color.WHITE)
            box.setHintTextColor(Color.parseColor("#CCFFFFFF"))
        }
        for (b in listOf(button, goBtn, grabBtn)) {
            b.background = glass(16, "#44FFFFFF", "#88FFFFFF")
            b.setTextColor(Color.WHITE)
        }
        quality.backgroundTintList = ColorStateList.valueOf(Color.WHITE)
        bar.progressTintList = ColorStateList.valueOf(Color.WHITE)
        bar.progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))

        quality.adapter = object : ArrayAdapter<String>(
            this, android.R.layout.simple_spinner_dropdown_item, labels
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                return v
            }
        }

        // Tabs
        for (i in tabs.indices) {
            tabs[i].setOnClickListener { selectTab(i) }
        }

        // Browse tab (YouTube jaisa)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = WebViewClient()
        web.loadUrl("https://m.youtube.com")
        goBtn.setOnClickListener { goSearch() }
        searchBox.setOnEditorActionListener { _, _, _ ->
            goSearch()
            true
        }
        grabBtn.setOnClickListener {
            val u = web.url ?: ""
            if (u.startsWith("http")) {
                linkBox.setText(u)
                selectTab(0)
                status.text = "Link mil gaya. Quality chuno aur Download dabao"
            } else {
                Toast.makeText(this, "Pehle koi video kholo", Toast.LENGTH_SHORT).show()
            }
        }

        // Files tab
        fileAdapter = object : ArrayAdapter<DlFile>(this, android.R.layout.simple_list_item_2, files) {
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

        if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { linkBox.setText(extractUrl(it)) }
        }

        selectTab(0)

        // Download tab ke neeche chhota credit
        val credit = TextView(this).apply {
            text = "Pallavi created by Mr_Np"
            textSize = 12f
            setTextColor(Color.parseColor("#B3FFFFFF"))
            setPadding(0, dpi(24), 0, 0)
        }
        (panels[0] as LinearLayout).addView(credit)

        // Khulte hi animated splash: "Pallavi created by Mr_Np"
        val splash = FrameLayout(this)
        splash.addView(
            LiquidBackgroundView(this),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val splashTitle = TextView(this).apply {
            text = "Pallavi"
            textSize = 48f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            alpha = 0f
            scaleX = 0.4f
            scaleY = 0.4f
        }
        val splashCredit = TextView(this).apply {
            text = ""
            textSize = 18f
            setTextColor(Color.parseColor("#E6FFFFFF"))
            gravity = Gravity.CENTER
            setPadding(0, dpi(12), 0, 0)
            alpha = 0f
            translationY = dpi(24).toFloat()
        }
        box.addView(splashTitle)
        box.addView(splashCredit)
        splash.addView(
            box,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            )
        )
        root.addView(
            splash,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // 1) "Pallavi" zoom + fade in (overshoot)
        splashTitle.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(900L).setInterpolator(OvershootInterpolator(1.6f)).start()

        // 2) "created by Mr_Np" neeche se upar slide + typewriter
        val creditText = "created by Mr_Np"
        splashCredit.animate().alpha(1f).translationY(0f)
            .setStartDelay(700L).setDuration(500L).setInterpolator(DecelerateInterpolator()).start()
        ValueAnimator.ofInt(0, creditText.length).apply {
            startDelay = 800L
            duration = 900L
            addUpdateListener { splashCredit.text = creditText.substring(0, it.animatedValue as Int) }
            start()
        }

        // 3) Halka pulse, phir poora splash fade-out
        splashTitle.postDelayed({
            splashTitle.animate().scaleX(1.08f).scaleY(1.08f).setDuration(500L).start()
        }, 1900L)
        splash.animate().alpha(0f).setStartDelay(2800L).setDuration(700L)
            .withEndAction { root.removeView(splash) }
            .start()

        button.isEnabled = false
        status.text = "Taiyaar ho raha hai..."
        Thread {
            try {
                YoutubeDL.getInstance().init(application)
                FFmpeg.getInstance().init(application)
            } catch (e: Exception) {
                runOnUiThread { status.text = "Setup error: ${e.message}" }
                return@Thread
            }
            runOnUiThread { status.text = "yt-dlp update ho raha hai (10-30 second)..." }
            try {
                YoutubeDL.getInstance().updateYoutubeDL(application, YoutubeDL.UpdateChannel.NIGHTLY)
            } catch (e: Exception) {
                // update na ho paye to bundled version se kaam chalega
            }
            runOnUiThread {
                button.isEnabled = true
                status.text = "Link paste karo aur Download dabao"
            }
        }.start()

        button.setOnClickListener { startDownload() }
    }

    private fun selectTab(i: Int) {
        currentTab = i
        for (k in panels.indices) {
            panels[k].visibility = if (k == i) View.VISIBLE else View.GONE
        }
        for (k in tabs.indices) {
            if (k == i) {
                tabs[k].background = glass(20, "#55FFFFFF", "#99FFFFFF")
            } else {
                tabs[k].setBackgroundColor(Color.TRANSPARENT)
            }
        }
        if (i == 2) {
            refreshFiles()
            if (!hasMediaPermission() && !askedPermission) {
                askedPermission = true
                requestMediaPermission()
            }
        }
    }

    private fun goSearch() {
        val q = searchBox.text.toString().trim()
        if (q.isEmpty()) return
        val target = when {
            q.startsWith("http") -> q
            q.contains(".") && !q.contains(" ") -> "https://$q"
            else -> "https://m.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8")
        }
        web.loadUrl(target)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (currentTab == 1 && web.canGoBack()) {
            web.goBack()
        } else if (currentTab != 0) {
            selectTab(0)
        } else {
            super.onBackPressed()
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
        refreshFiles()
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
            // list khali rahegi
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
            Toast.makeText(this, "Is file ko kholne wala player nahi mila", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(f: DlFile) {
        AlertDialog.Builder(this)
            .setTitle("Delete karein?")
            .setMessage(f.name)
            .setPositiveButton("Delete") { _, _ ->
                try {
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, f.id)
                    contentResolver.delete(uri, null, null)
                    refreshFiles()
                } catch (e: Exception) {
                    Toast.makeText(this, "Ye file yahan se delete nahi ho paayi", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Download ----------

    // Text mein se pehla http link nikalta hai (share text ke liye)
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
        // mp4 ho sake to mp4, warna mkv (8K/4K ke liye zaroori)
        req.addOption("--merge-output-format", "mp4/mkv")
        return req
    }

    private fun startDownload() {
        val url = extractUrl(linkBox.text.toString())
        if (!url.startsWith("http")) {
            status.text = "Sahi link daalo"
            return
        }
        val tmp = File(getExternalFilesDir(null), "tmp")
        val choice = quality.selectedItemPosition

        button.isEnabled = false
        bar.progress = 0
        status.text = "Download shuru ho raha hai..."
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        Thread {
            var lastError = "Unknown error"
            var done = false
            for (attempt in 0..2) {
                try {
                    tmp.deleteRecursively()
                    tmp.mkdirs()
                    if (attempt > 0) {
                        runOnUiThread { status.text = "Dusra tareeka try ho raha hai (${attempt + 1}/3)..." }
                    }
                    val req = buildRequest(url, tmp, choice, attempt)
                    YoutubeDL.getInstance().execute(req) { progress, _, _ ->
                        runOnUiThread {
                            val p = progress.toInt().coerceIn(0, 100)
                            bar.progress = p
                            status.text = "Download: $p%"
                        }
                    }
                    val found = tmp.listFiles()
                        ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                        ?: emptyList()
                    if (found.isEmpty()) throw Exception("Koi file download nahi hui")
                    runOnUiThread { status.text = "File save ho rahi hai..." }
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
                if (done) {
                    bar.progress = 100
                    status.text = "Ho gaya! Files tab mein dekho (Downloads / Pallavi)."
                    refreshFiles()
                } else {
                    status.text = "Error: $lastError"
                }
                button.isEnabled = true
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

/** Behta hua "liquid" background: gradient + ghoomte rang ke blobs + lehrati waves */
class LiquidBackgroundView(context: Context) : View(context) {

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private var phase = 0f
    private var blobR = 0f
    private var blobShaders: List<RadialGradient> = emptyList()

    private val animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
        duration = 14000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        basePaint.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(Color.parseColor("#3A0CA3"), Color.parseColor("#7209B7"), Color.parseColor("#F72585")),
            null, Shader.TileMode.CLAMP
        )
        blobR = maxOf(w, h) * 0.45f
        blobShaders = listOf("#4CC9F0", "#F72585", "#B5179E").map {
            val c = Color.parseColor(it)
            RadialGradient(
                0f, 0f, blobR,
                intArrayOf(
                    Color.argb(150, Color.red(c), Color.green(c), Color.blue(c)),
                    Color.argb(0, Color.red(c), Color.green(c), Color.blue(c))
                ),
                null, Shader.TileMode.CLAMP
            )
        }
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
        canvas.drawRect(0f, 0f, w, h, basePaint)

        for (i in blobShaders.indices) {
            val k = (i % 2) + 1
            val x = w * (0.5f + 0.35f * sin(phase * k + i * 2.1f))
            val y = h * (0.5f + 0.35f * cos(phase * (3 - k) + i * 1.3f))
            blobPaint.shader = blobShaders[i]
            canvas.save()
            canvas.translate(x, y)
            canvas.drawCircle(0f, 0f, blobR, blobPaint)
            canvas.restore()
        }

        drawWave(canvas, w, h, h * 0.62f, h * 0.025f, 1.5f, 1, 0f, Color.argb(60, 255, 255, 255))
        drawWave(canvas, w, h, h * 0.72f, h * 0.030f, 1.2f, 2, 1.7f, Color.argb(55, 114, 9, 183))
        drawWave(canvas, w, h, h * 0.82f, h * 0.035f, 1.0f, 1, 3.1f, Color.argb(70, 58, 12, 163))
        drawWave(canvas, w, h, h * 0.90f, h * 0.020f, 2.0f, 3, 4.4f, Color.argb(50, 255, 255, 255))
    }

    private fun drawWave(
        c: Canvas, w: Float, h: Float, baseY: Float, amp: Float,
        cycles: Float, speed: Int, offset: Float, color: Int
    ) {
        path.reset()
        path.moveTo(0f, h)
        val step = 8f
        var x = 0f
        while (x <= w + step) {
            val y = baseY + amp * sin((x / w) * cycles * 2f * PI.toFloat() + phase * speed + offset)
            path.lineTo(x, y)
            x += step
        }
        path.lineTo(w + step, h)
        path.close()
        wavePaint.color = color
        c.drawPath(path, wavePaint)
    }
}
 
