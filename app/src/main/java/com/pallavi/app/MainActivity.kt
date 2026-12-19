package com.pallavi.app

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.URLConnection
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : Activity() {

    private lateinit var linkBox: EditText
    private lateinit var quality: Spinner
    private lateinit var button: Button
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView

    private val options = arrayOf("Best quality", "720p", "480p", "Sirf audio (MP3)")

    private fun dpi(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun glass(radiusDp: Int, fill: String, stroke: String): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dpi(radiusDp).toFloat()
            setColor(Color.parseColor(fill))
            setStroke(dpi(1), Color.parseColor(stroke))
        }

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

        // Glass style
        linkBox.background = glass(16, "#33FFFFFF", "#66FFFFFF")
        linkBox.setPadding(dpi(16), dpi(14), dpi(16), dpi(14))
        linkBox.setTextColor(Color.WHITE)
        linkBox.setHintTextColor(Color.parseColor("#CCFFFFFF"))
        button.background = glass(16, "#44FFFFFF", "#88FFFFFF")
        button.setTextColor(Color.WHITE)
        quality.backgroundTintList = ColorStateList.valueOf(Color.WHITE)
        bar.progressTintList = ColorStateList.valueOf(Color.WHITE)
        bar.progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))

        quality.adapter = object : ArrayAdapter<String>(
            this, android.R.layout.simple_spinner_dropdown_item, options
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Color.WHITE)
                return v
            }
        }

        if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { linkBox.setText(extractUrl(it)) }
        }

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

    // Text mein se pehla http link nikalta hai (Instagram/Facebook share text ke liye)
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

        if (choice == 3) {
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
            return req
        }

        val h = when (choice) {
            1 -> "720"
            2 -> "480"
            else -> ""
        }
        val fmt = when {
            attempt == 0 && h.isEmpty() -> "bv*+ba/b"
            attempt == 0 -> "bv*[height<=$h]+ba/b[height<=$h]/b"
            attempt == 1 -> "b/bv*+ba"
            else -> "best"
        }
        req.addOption("-f", fmt)
        req.addOption("--merge-output-format", "mp4")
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
                    val files = tmp.listFiles()
                        ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                        ?: emptyList()
                    if (files.isEmpty()) throw Exception("Koi file download nahi hui")
                    files.forEach {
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
                if (done) {
                    bar.progress = 100
                    status.text = "Ho gaya! Downloads / Pallavi folder mein mil jayega."
                } else {
                    status.text = "Error: $lastError"
                }
                button.isEnabled = true
            }
        }.start()
    }

    private fun saveToDownloads(file: File) {
        val mime = URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream"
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

        // Ghoomte rang ke blobs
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

        // Lehrati waves (liquid ki tarah)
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
