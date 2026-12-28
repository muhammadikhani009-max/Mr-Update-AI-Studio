package com.sherinah.ai

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class CoinsActivity : Activity() {

    private lateinit var info: TextView

    private val names = mapOf(
        "chat" to "Chat message",
        "attachment" to "Chat with a file",
        "speech" to "Voice to text",
        "image" to "AI image",
        "music_video" to "Music video",
        "ai_video" to "AI video",
        "welcome" to "Welcome coins",
        "gift" to "Gift"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        info = TextView(this).apply { textSize = 16f }
        layout.addView(info)
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { action() }
            layout.addView(this)
        }
        button("Refresh") { load() }
        button("Back") { finish() }
        setContentView(ScrollView(this).apply { addView(layout) })
        load()
    }

    private fun load() {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            info.text = "Please sign in first."
            return
        }
        info.text = "Loading your coins..."
        user.getIdToken(false).addOnCompleteListener { task ->
            val token = if (task.isSuccessful) task.result?.token else null
            if (token == null) {
                info.text = "Please sign in again."
            } else {
                thread { fetch(token) }
            }
        }
    }

    private fun fetch(token: String) {
        var connection: HttpURLConnection? = null
        val message = try {
            connection = URL("https://mr-update-assistant-ai.onrender.com/coins")
                .openConnection() as HttpURLConnection
            connection.connectTimeout = 60000
            connection.readTimeout = 60000
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (connection.responseCode == 200) {
                describe(JSONObject(connection.inputStream.bufferedReader().use { it.readText() }))
            } else {
                "Could not load your coins (error ${connection.responseCode})."
            }
        } catch (e: Exception) {
            "Could not reach the server. Tap Refresh to try again."
        } finally {
            connection?.disconnect()
        }
        runOnUiThread { info.text = message }
    }

    private fun label(reason: String): String =
        if (reason.startsWith("refund ")) "Refund: " + label(reason.removePrefix("refund "))
        else names[reason] ?: reason

    private fun describe(data: JSONObject): String {
        val text = StringBuilder()
        text.append("Your coins: ${data.getInt("balance")}\n")
        text.append("Free chats left today: ${data.getInt("free_chats_left")}\n")
        if (!data.getBoolean("enabled")) {
            text.append("Coins are not being charged yet.\n")
        }

        text.append("\nWhat things cost\n")
        val costs = data.getJSONObject("costs")
        costs.keys().forEach { text.append("${label(it)}: ${costs.getInt(it)} coins\n") }

        text.append("\nCoin packs (buying is coming soon)\n")
        val packs = data.getJSONObject("packs")
        listOf("small", "medium", "large").forEach {
            val pack = packs.getJSONObject(it)
            text.append("UGX ${pack.getInt("price")} = ${pack.getInt("coins")} coins\n")
        }

        text.append("\nRecent activity\n")
        val history = data.getJSONArray("history")
        for (i in 0 until history.length()) {
            val entry = history.getJSONObject(i)
            val change = entry.getInt("change")
            val sign = if (change > 0) "+" else ""
            text.append("$sign$change  ${label(entry.getString("reason"))}\n")
        }
        return text.toString()
    }
}
