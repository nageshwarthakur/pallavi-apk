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
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { linkBox.setText(it.trim()) }
        }

        button.isEnabled = false
        status.text = "Taiyaar ho raha hai..."
        Thread {
            try {
                YoutubeDL.getInstance().init(application)
                FFmpeg.getInstance().init(application)
                runOnUiThread {
                    button.isEnabled = true
                    status.text = "Link paste karo aur Download dabao"
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Setup error: ${e.message}" }
            }
        }.start()

        button.setOnClickListener { startDownload() }
    }

    private fun startDownload() {
        val url = linkBox.text.toString().trim()
        if (!url.startsWith("http")) {
            status.text = "Sahi link daalo"
            return
        }
        val tmp = File(getExternalFilesDir(null), "tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        val choice = quality.selectedItemPosition

        button.isEnabled = false
        bar.progress = 0
        status.text = "Download shuru ho raha hai..."

        Thread {
            try {
                val req = YoutubeDLRequest(url)
                req.addOption("--no-playlist")
                req.addOption("-o", tmp.absolutePath + "/%(title).80s.%(ext)s")
                when (choice) {
                    0 -> {
                        req.addOption("-f", "bv*+ba/b")
                        req.addOption("--merge-output-format", "mp4")
                    }
                    1 -> {
                        req.addOption("-f", "bv*[height<=720]+ba/b[height<=720]")
                        req.addOption("--merge-output-format", "mp4")
                    }
                    2 -> {
                        req.addOption("-f", "bv*[height<=480]+ba/b[height<=480]")
                        req.addOption("--merge-output-format", "mp4")
                    }
                    else -> {
                        req.addOption("-x")
                        req.addOption("--audio-format", "mp3")
                    }
                }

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
                files.forEach {
                    saveToDownloads(it)
                    it.delete()
                }
                runOnUiThread {
                    bar.progress = 100
                    status.text = "Ho gaya! Downloads / Pallavi folder mein mil jayega."
                    button.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "Error: ${e.message}"
                    button.isEnabled = true
                }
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
