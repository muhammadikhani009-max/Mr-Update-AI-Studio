package com.sherinah.ai

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.ImageView
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.VideoView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

private const val PICTURE = 1
private const val SOUND = 2
private const val SAVE = 3

class VideoActivity : Activity() {

    private var picture: Uri? = null
    private var sound: Uri? = null
    private lateinit var status: TextView
    private lateinit var makeButton: Button
    private lateinit var saveButton: Button
    private lateinit var preview: ImageView
    private lateinit var listenButton: Button
    private lateinit var videoView: VideoView
    private var player: MediaPlayer? = null

    private val videoFile by lazy { File(cacheDir, "music-video.mp4") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
            layout.addView(this)
        }
        status = TextView(this).apply {
            text = "Choose a picture and a short sound (up to 60 seconds)."
            textSize = 16f
        }
        layout.addView(status)
        button("Choose picture") { pick("image/*", PICTURE) }
        preview = ImageView(this).apply { adjustViewBounds = true }
        layout.addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, pad * 10))
        preview.visibility = android.view.View.GONE
        button("Choose sound") { pick("audio/*", SOUND) }
        listenButton = button("Play sound") { toggleSound() }
        listenButton.isEnabled = false
        makeButton = button("Make video") { makeVideo() }
        saveButton = button("Save video") { save() }
        saveButton.isEnabled = false
        videoView = VideoView(this)
        layout.addView(videoView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, pad * 18))
        videoView.visibility = android.view.View.GONE
        button("Back") { finish() }
        setContentView(ScrollView(this).apply { addView(layout) })
    }

    private fun pick(type: String, code: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(type)
        startActivityForResult(intent, code)
    }

    private fun save() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_TITLE, "music-video.mp4")
        startActivityForResult(intent, SAVE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            PICTURE -> {
                picture = uri
                status.text = "Picture chosen."
                showPicture(uri)
            }
            SOUND -> {
                sound = uri
                status.text = "Sound chosen. Tap Play sound to test it."
                stopSound()
                listenButton.isEnabled = true
            }
            SAVE -> try {
                contentResolver.openOutputStream(uri)!!.use { out ->
                    videoFile.inputStream().use { it.copyTo(out) }
                }
                status.text = "Video saved."
            } catch (e: Exception) {
                status.text = "Could not save the video."
            }
        }
    }

    private fun showPicture(uri: Uri) {
        try {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, size) }
            var sample = 1
            while (maxOf(size.outWidth, size.outHeight) / sample > 1000) sample *= 2
            val small = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = contentResolver.openInputStream(uri)!!.use {
                BitmapFactory.decodeStream(it, null, small)
            }
            preview.setImageBitmap(bitmap)
            preview.visibility = android.view.View.VISIBLE
        } catch (e: Exception) {
            status.text = "Could not show that picture."
        }
    }

    private fun toggleSound() {
        if (player != null) {
            stopSound()
            return
        }
        val uri = sound ?: return
        videoView.pause()
        player = MediaPlayer.create(this, uri)
        if (player == null) {
            status.text = "Could not play that sound."
            return
        }
        player?.setOnCompletionListener { stopSound() }
        player?.start()
        listenButton.text = "Stop sound"
    }

    private fun stopSound() {
        player?.release()
        player = null
        listenButton.text = "Play sound"
    }

    private fun showVideo() {
        videoView.visibility = android.view.View.VISIBLE
        val controls = MediaController(this)
        controls.setAnchorView(videoView)
        videoView.setMediaController(controls)
        videoView.setVideoPath(videoFile.absolutePath)
        videoView.setOnPreparedListener {
            stopSound()
            videoView.start()
        }
    }

    override fun onPause() {
        super.onPause()
        stopSound()
        videoView.pause()
    }

    private fun makeVideo() {
        val pic = picture
        val snd = sound
        if (pic == null || snd == null) {
            status.text = "Choose a picture and a sound first."
            return
        }
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            status.text = "Please sign in first."
            return
        }
        stopSound()
        videoView.stopPlayback()
        videoView.visibility = android.view.View.GONE
        makeButton.isEnabled = false
        saveButton.isEnabled = false
        status.text = "Making your video. This can take a few minutes..."
        user.getIdToken(false).addOnCompleteListener { task ->
            val token = if (task.isSuccessful) task.result?.token else null
            if (token == null) {
                status.text = "Please sign in again."
                makeButton.isEnabled = true
            } else {
                thread { upload(token, pic, snd) }
            }
        }
    }

    private fun upload(token: String, pic: Uri, snd: Uri) {
        var connection: HttpURLConnection? = null
        var message = "Video ready. Watch it below, then tap Save video."
        var ready = false
        try {
            val boundary = "video${System.currentTimeMillis()}"
            connection = URL("https://mr-update-assistant-ai.onrender.com/video/make")
                .openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 60000
            connection.readTimeout = 300000
            connection.setChunkedStreamingMode(0)
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

            DataOutputStream(connection.outputStream).use { out ->
                listOf("picture" to pic, "sound" to snd).forEach { (name, uri) ->
                    val type = contentResolver.getType(uri) ?: "application/octet-stream"
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$name\"; filename=\"$name\"\r\n")
                    out.writeBytes("Content-Type: $type\r\n\r\n")
                    contentResolver.openInputStream(uri)!!.use { it.copyTo(out) }
                    out.writeBytes("\r\n")
                }
                out.writeBytes("--$boundary--\r\n")
            }

            val code = connection.responseCode
            if (code == 200) {
                connection.inputStream.use { input ->
                    videoFile.outputStream().use { input.copyTo(it) }
                }
                ready = true
            } else {
                val body = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                message = try {
                    JSONObject(body).getString("detail")
                } catch (e: Exception) {
                    "Server error: $code"
                }
            }
        } catch (e: Exception) {
            message = "Could not reach the server. Try again."
        } finally {
            connection?.disconnect()
        }
        runOnUiThread {
            status.text = message
            makeButton.isEnabled = true
            saveButton.isEnabled = ready
            if (ready) showVideo()
        }
    }
}
