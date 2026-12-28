package com.sherinah.ai

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.TextView
import android.widget.VideoView
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class AiVideoActivity : Activity() {

    private var withPicture = false
    private var picture: Uri? = null
    private lateinit var prompt: EditText
    private lateinit var status: TextView
    private lateinit var preview: ImageView
    private lateinit var videoView: VideoView
    private lateinit var makeButton: Button
    private lateinit var saveButton: Button

    private val videoFile by lazy { File(cacheDir, "ai-video.mp4") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        withPicture = intent.getBooleanExtra("withPicture", false)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val wide = LinearLayout.LayoutParams.MATCH_PARENT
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
            text = (if (withPicture) "Image to Video" else "Text to Video") +
                ": a 5-second video. Cost: 180 coins when coins are on."
            textSize = 16f
        }
        layout.addView(status)

        preview = ImageView(this).apply { visibility = View.GONE }
        if (withPicture) {
            button("Choose picture") {
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*"),
                    1
                )
            }
            layout.addView(preview, LinearLayout.LayoutParams(wide, pad * 10))
        }

        prompt = EditText(this).apply {
            hint = "Describe what should happen (English works best)"
            minLines = 3
        }
        layout.addView(prompt)

        makeButton = button("Make video") { make() }
        videoView = VideoView(this).apply { visibility = View.GONE }
        layout.addView(videoView, LinearLayout.LayoutParams(wide, pad * 16))
        saveButton = button("Save video") {
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("video/mp4")
                    .putExtra(Intent.EXTRA_TITLE, "ai-video.mp4"),
                2
            )
        }
        saveButton.isEnabled = false
        button("Back") { finish() }
        setContentView(ScrollView(this).apply { addView(layout) })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == 1) {
            picture = uri
            preview.setImageURI(uri)
            preview.visibility = View.VISIBLE
        } else if (requestCode == 2) {
            status.text = try {
                contentResolver.openOutputStream(uri)!!.use { out ->
                    videoFile.inputStream().use { it.copyTo(out) }
                }
                "Video saved."
            } catch (e: Exception) {
                "Could not save the video."
            }
        }
    }

    private fun make() {
        val words = prompt.text.toString().trim()
        val pic = picture
        val user = FirebaseAuth.getInstance().currentUser
        if (words.length < 3) {
            status.text = "Describe your video first."
            return
        }
        if (withPicture && pic == null) {
            status.text = "Choose a picture first."
            return
        }
        if (user == null) {
            status.text = "Please sign in first."
            return
        }
        makeButton.isEnabled = false
        saveButton.isEnabled = false
        videoView.stopPlayback()
        videoView.visibility = View.GONE
        status.text = "Making your video. Keep this screen open..."
        user.getIdToken(false).addOnCompleteListener { task ->
            val token = if (task.isSuccessful) task.result?.token else null
            if (token == null) {
                status.text = "Please sign in again."
                makeButton.isEnabled = true
            } else {
                thread { send(token, words, if (withPicture) pic else null) }
            }
        }
    }

    private fun send(token: String, words: String, pic: Uri?) {
        var connection: HttpURLConnection? = null
        var message = "Video ready. Watch it below, then save it."
        var ready = false
        try {
            val boundary = "ai${System.currentTimeMillis()}"
            connection = URL("https://mr-update-assistant-ai.onrender.com/video/ai")
                .openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 60000
            connection.readTimeout = 420000
            connection.setChunkedStreamingMode(0)
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

            DataOutputStream(connection.outputStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"prompt\"\r\n\r\n")
                out.write(words.toByteArray(Charsets.UTF_8))
                out.writeBytes("\r\n")
                if (pic != null) {
                    val type = contentResolver.getType(pic) ?: "image/jpeg"
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"picture\"; filename=\"picture\"\r\n")
                    out.writeBytes("Content-Type: $type\r\n\r\n")
                    contentResolver.openInputStream(pic)!!.use { it.copyTo(out) }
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
            message = "Connection lost. Check My Coins before trying again."
        } finally {
            connection?.disconnect()
        }
        runOnUiThread {
            status.text = message
            makeButton.isEnabled = true
            saveButton.isEnabled = ready
            if (ready) {
                videoView.visibility = View.VISIBLE
                videoView.setMediaController(MediaController(this))
                videoView.setVideoPath(videoFile.absolutePath)
                videoView.setOnPreparedListener { videoView.start() }
            }
        }
    }
}
