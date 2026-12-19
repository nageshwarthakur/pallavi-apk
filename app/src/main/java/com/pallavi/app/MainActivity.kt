package com.pallavi.app

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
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

class MainActivity : Activity() {

    private lateinit var linkBox: EditText
    private lateinit var quality: Spinner
    private lateinit var button: Button
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView

    private val options = arrayOf("Best quality", "720p", "480p", "Sirf audio (MP3)")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        linkBox = findViewById(R.id.linkBox)
        quality = findViewById(R.id.quality)
        button = findViewById(R.id.button)
        bar = findViewById(R.id.bar)
        status = findViewById(R.id.status)

        quality.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options)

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
            // Doosri/teesri koshish: alag YouTube clients (dusri sites par asar nahi padta)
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
