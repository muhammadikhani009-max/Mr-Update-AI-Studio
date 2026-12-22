
package com.sherinah.ai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import com.google.firebase.auth.FirebaseAuth

class MainActivity : Activity() {

private var imageToSave: android.graphics.Bitmap? = null

    companion object {
    	
    private const val SAMPLE_RATE = 16000
    private const val AUDIO_REQUEST_CODE = 101
    
    private const val VOICE_NOTE_REQUEST_CODE = 103
    private const val ATTACHMENT_PICKER_REQUEST_CODE = 104
}

    
    private lateinit var auth: FirebaseAuth
private lateinit var studioWebView: WebView
private lateinit var messageInput: EditText
private lateinit var studioComposer: LinearLayout
private lateinit var studioActionsScroll: LinearLayout

private val executor = Executors.newSingleThreadExecutor()

private val voiceLanguagePreferences by lazy {
    getSharedPreferences(
        "mr_update_voice_settings",
        Context.MODE_PRIVATE
    )
}

@Volatile
private var selectedVoiceLanguage = "eng"
    private val mainHandler = Handler(Looper.getMainLooper())

    private val lightBackground = Color.WHITE

    private lateinit var chatMessagesLayout: LinearLayout
    private lateinit var chatScrollView: ScrollView
    
    private val conversationHistory = ArrayList<JSONObject>()

    private lateinit var chatPreferences: SharedPreferences
    private val savedChats = ArrayList<JSONObject>()
    private var currentChatId = ""
    @Volatile
private var permanentOwnerAccess = false

    @Volatile private var ttsSpeaking = false
    @Volatile private var voiceActive = false
    @Volatile private var voiceProcessing = false
    @Volatile private var interruptionDetected = false

private var textToSpeech: TextToSpeech? = null
private var ttsReady = false
private var ttsInitializing = false

@Volatile private var audioRecord: AudioRecord? = null
@Volatile private var audioThread: Thread? = null
@Volatile private var voiceSegmentUploading = false
private val voiceAsrExecutor = Executors.newSingleThreadExecutor()
private var echoCanceler: AcousticEchoCanceler? = null
private var noiseSuppressor: NoiseSuppressor? = null
private var gainControl: AutomaticGainControl? = null
@Volatile private var voiceNoteRecording = false
@Volatile private var voiceNoteRecorder: AudioRecord? = null
@Volatile private var voiceNoteThread: Thread? = null
private val voiceNoteSegments = mutableListOf<String>()
private val voiceNoteAudio = ByteArrayOutputStream()
private var pendingVoiceNoteText = ""

private lateinit var welcomeText: TextView
private lateinit var voiceButton: Button
private lateinit var stopVoiceButton: Button
private lateinit var recordVoiceNoteButton: Button
private lateinit var stopVoiceNoteButton: Button
private lateinit var sendVoiceNoteButton: Button
private lateinit var cancelVoiceNoteButton: Button
private lateinit var voiceNotePreview: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    auth = FirebaseAuth.getInstance()

    selectedVoiceLanguage =
        voiceLanguagePreferences.getString("language", "eng") ?: "eng"

    checkAuthentication()
}

    private fun initializeChatStorage() {
        val userId = auth.currentUser?.uid ?: return
        chatPreferences = getSharedPreferences(
            "mr_update_chats_$userId",
            Context.MODE_PRIVATE
        )
        savedChats.clear()

        try {
            val stored = chatPreferences.getString("saved_chats", "[]")
            val array = JSONArray(stored)
            for (i in 0 until array.length()) {
                savedChats.add(array.getJSONObject(i))
            }
        } catch (_: Exception) {
            savedChats.clear()
        }

        currentChatId = UUID.randomUUID().toString()
        conversationHistory.clear()
    }

    private fun saveChats() {
        if (!::chatPreferences.isInitialized) return

        val array = JSONArray()
        savedChats.forEach { array.put(it) }

        chatPreferences.edit()
            .putString("saved_chats", array.toString())
            .apply()
    }

    private fun checkAuthentication() {
        val user = auth.currentUser
        if (user == null) {
            showAuthScreen()
        } else {
            user.reload().addOnCompleteListener {
                if (auth.currentUser?.isEmailVerified == true) {
                    initializeChatStorage()
                    showAssistantScreen()
                } else {
                    showVerificationScreen()
                }
            }
        }
    }

    private fun createLayout(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            setBackgroundColor(lightBackground)
            setPadding(dp(12), dp(10), dp(12), dp(8))
        }
    }

    private fun addTitle(layout: LinearLayout, text: String) {
        val title = TextView(this).apply {
            this.text = text
            textSize = 28f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
        }
        layout.addView(title)
    }

    private fun addInput(
        layout: LinearLayout,
        hintText: String,
        password: Boolean = false
    ): EditText {
        val field = EditText(this).apply {
            hint = hintText
            textSize = 16f
            setTextColor(Color.BLACK)
            setHintTextColor(Color.GRAY)
            inputType = if (password) 129 else 33
        }
        layout.addView(
            field,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return field
    }

    private fun addButton(
        layout: LinearLayout,
        text: String,
        action: () -> Unit
    ) {
        val button = Button(this).apply {
            this.text = text
            setOnClickListener { action() }
        }
        layout.addView(
            button,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun showAuthScreen() {
        stopVoiceSession()
        conversationHistory.clear()

        val layout = createLayout()
        layout.setPadding(0, dp(10), 0, dp(8))
        addTitle(layout, "Mr.Update Assistant AI")

        val message = TextView(this).apply {
            text = "Create an account or login to continue."
            textSize = 17f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
        }
        layout.addView(message)

        val email = addInput(layout, "Email address")
        val password = addInput(layout, "Password", true)

        addButton(layout, "Create Account") {
            val emailText = email.text.toString().trim()
            val passwordText = password.text.toString()

            if (emailText.isEmpty() || passwordText.isEmpty()) {
                showMessage("Enter your email and password.")
            } else if (passwordText.length < 6) {
                showMessage("Password must be at least 6 characters.")
            } else {
                auth.createUserWithEmailAndPassword(emailText, passwordText)
                    .addOnCompleteListener { task ->
                        if (task.isSuccessful) {
                            auth.currentUser?.sendEmailVerification()
                                ?.addOnCompleteListener { verification ->
                                    showVerificationScreen()
                                    if (verification.isSuccessful) {
                                        showMessage("Verification email sent.")
                                    } else {
                                        showMessage("Could not send email. Try resending.")
                                    }
                                }
                        } else {
                            showMessage(
                                task.exception?.localizedMessage
                                    ?: "Registration failed."
                            )
                        }
                    }
            }
        }

        addButton(layout, "Login") {
            val emailText = email.text.toString().trim()
            val passwordText = password.text.toString()

            if (emailText.isEmpty() || passwordText.isEmpty()) {
                showMessage("Enter your email and password.")
            } else {
                auth.signInWithEmailAndPassword(emailText, passwordText)
                    .addOnCompleteListener { task ->
                        if (task.isSuccessful) checkAuthentication()
                        else showMessage(
                            task.exception?.localizedMessage ?: "Login failed."
                        )
                    }
            }
        }
        
setContentView(layout)
    }

    private fun showVerificationScreen() {
        stopVoiceSession()

        val layout = createLayout()
        addTitle(layout, "Verify Your Email")

        val message = TextView(this).apply {
            text = "We sent a verification link to your email. Open your email, click the link, and return here."
            textSize = 17f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            setPadding(10, 30, 10, 30)
        }
        layout.addView(message)

        addButton(layout, "I Have Verified My Email") {
            auth.currentUser?.reload()?.addOnCompleteListener { task ->
                if (task.isSuccessful &&
                    auth.currentUser?.isEmailVerified == true
                ) {
                    initializeChatStorage()
                    showMessage("Email verified successfully!")
                    showAssistantScreen()
                } else {
                    showMessage("Email not verified yet. Check your inbox.")
                }
            }
        }

        addButton(layout, "Resend Verification Email") {
            auth.currentUser?.sendEmailVerification()
                ?.addOnCompleteListener { task ->
                    if (task.isSuccessful) {
                        showMessage("Verification email sent.")
                    } else {
                        showMessage("Unable to send email. Try again later.")
                    }
                }
        }

        addButton(layout, "Logout") {
            auth.signOut()
            showAuthScreen()
        }

        setContentView(layout)
    }

    private fun showAssistantScreen() {
        stopVoiceSession()
        val layout = createLayout()

        var mode = "chat"
        val studioPrefs = getSharedPreferences("studio_settings", MODE_PRIVATE)

        fun buildRequest(topic: String): String {
            val style = studioPrefs.getString("style", "Realistic")
            val ratio = studioPrefs.getString("ratio", "1:1")
            val length = studioPrefs.getString("length", "15 seconds")
            return when (mode) {
                "image" -> "Write a detailed image generation prompt ($style style, $ratio) for: $topic"
                "video" -> "Write a video storyboard ($style style, $ratio, $length) for: $topic"
                "image-video" -> "Write an image-to-video motion prompt ($ratio, $length) for: $topic"
                "scripts" -> "Write a video script ($length) about: $topic"
                else -> topic
            }
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        



        val title = TextView(this).apply {
            text = "Mr.Update AI Studio"
            textSize = 19f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
        }

        val settingsButton = Button(this).apply {
            text = "⚙ Settings"
            isAllCaps = false
            setOnClickListener { showSettingsMenu() }
        }

        
        header.addView(
            title,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f)
        )
        header.addView(
            settingsButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        layout.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        welcomeText = TextView(this).apply {
            text = "Hello! Welcome to Mr.Update Assistant AI. How can I help you today?"
            textSize = 13f
            setTextColor(Color.DKGRAY)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }

        layout.addView(
            welcomeText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        chatScrollView = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.WHITE)
        }

        chatMessagesLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }

        chatScrollView.addView(
            chatMessagesLayout,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        layout.addView(
            chatScrollView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        addChatBubble("Ms.Update", "Hello! How can I help you today?", false)
        

studioWebView = WebView(this).apply {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = true

    webViewClient = WebViewClient()
    webChromeClient = WebChromeClient()

    
addJavascriptInterface(object {

    @android.webkit.JavascriptInterface
    fun sendChat(message: String) {
        if (message.isBlank()) return

        sendMessageToAI(message) { reply ->
            runOnUiThread {
                val safeReply = JSONObject.quote(reply)
                studioWebView.evaluateJavascript(
                    "window.onStudioReply($safeReply)",
                    null
                )
            }
        }
    }
        @android.webkit.JavascriptInterface
    fun startVoice() {
        runOnUiThread {
            startVoiceSession()
        }
    }

    @android.webkit.JavascriptInterface
    fun stopVoice() {
        runOnUiThread {
            stopVoiceSession()
        }
    }

    @android.webkit.JavascriptInterface
    fun openAttachment() {
        runOnUiThread {
            openAttachmentPicker()
        }
    }
@android.webkit.JavascriptInterface
fun openSettings() {
    runOnUiThread {
        showSettingsMenu()
    }
}

@android.webkit.JavascriptInterface
fun logout() {
    runOnUiThread {
        stopVoiceSession()
        auth.signOut()
        showAuthScreen()
    }
}
    @android.webkit.JavascriptInterface
fun startVoiceNote() {
    runOnUiThread {
        startVoiceNoteRecording()
    }
}

@android.webkit.JavascriptInterface
fun finishVoiceNote() {
    runOnUiThread {
        if (voiceNoteRecording) {
            finishVoiceNoteRecording(true)
        }
    }
}

    @android.webkit.JavascriptInterface
fun backToAssistant() {
    runOnUiThread {
        studioWebView.evaluateJavascript(
            "window.showStudioChat()",
            null
        )
    }
}

}, "AndroidBridge")


    loadUrl("file:///android_asset/ai_studio/index.html")
    visibility = View.GONE
}

layout.addView(
    studioWebView,
    LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        0,
        1f
    )
)

        studioComposer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        messageInput = EditText(this).apply {
            hint = "Type your message..."
            textSize = 15f
            setTextColor(Color.BLACK)
            setHintTextColor(Color.GRAY)
            minLines = 1
            maxLines = 3
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = roundedBackground(
                Color.rgb(245, 245, 245),
                dp(18).toFloat()
            )
        }
        val attachButton = Button(this).apply {
    text = "＋ Attach"
    isAllCaps = false
    setOnClickListener {
        openAttachmentPicker()
    }
}
val sendButton = Button(this).apply {
    text = "Send"
    isAllCaps = false
}

studioComposer.addView(
    attachButton,
    LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
)

studioComposer.addView(
    messageInput,
    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
)

studioComposer.addView(
    sendButton,
    LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
)

layout.addView(
    studioComposer,
    LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
)

        sendButton.setOnClickListener {
            val message = messageInput.text.toString().trim()
            if (message.isNotEmpty()) {
                sendButton.isEnabled = false
                messageInput.text.clear()
                if (mode == "image") {
                    val style = studioPrefs.getString("style", "Realistic")
                    generateImage("$message, $style style") {
                        sendButton.isEnabled = true
                    }
                } else {
                    sendMessageToAI(buildRequest(message)) { _ ->
                        sendButton.isEnabled = true
                    }
                }
            }
        }

         studioActionsScroll = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(8), dp(4), dp(8), dp(4))
}

        val actions = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_HORIZONTAL
}

        voiceButton = Button(this).apply {
            text = "🎤"
            isAllCaps = false
        }

        stopVoiceButton = Button(this).apply {
            text = "⏹"
            isAllCaps = false
            visibility = View.GONE
        }

        recordVoiceNoteButton = Button(this).apply {
            text = "🎙"
            isAllCaps = false
        }

        val logoutButton = Button(this).apply {
            text = "🚪"
            isAllCaps = false
        }
        


listOf(
    voiceButton,
    stopVoiceButton,
    recordVoiceNoteButton,
    logoutButton
).forEach { button ->
    actions.addView(
        button,
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    )
}

        studioActionsScroll.addView(
            actions,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        layout.addView(
    studioActionsScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        voiceButton.setOnClickListener { startVoiceSession() }

        stopVoiceButton.setOnClickListener {
            stopVoiceSession()
            welcomeText.text = "Voice session stopped. You can type or start voice again."
        }

        recordVoiceNoteButton.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startVoiceNoteRecording()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (voiceNoteRecording) finishVoiceNoteRecording(true)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (voiceNoteRecording) finishVoiceNoteRecording(false)
                    true
                }
                else -> true
            }
        }

        logoutButton.setOnClickListener {
            stopVoiceSession()
            auth.signOut()
            showAuthScreen()
        }

        
        stopVoiceNoteButton = Button(this)
        voiceNotePreview = TextView(this)
        sendVoiceNoteButton = Button(this)
        cancelVoiceNoteButton = Button(this)

        header.visibility = View.VISIBLE
welcomeText.visibility = View.VISIBLE
chatScrollView.visibility = View.VISIBLE
studioComposer.visibility = View.VISIBLE
studioActionsScroll.visibility = View.VISIBLE
studioWebView.visibility = View.GONE

// Feature buttons below the welcome text
                fun applyTheme() {
            val dark = studioPrefs.getBoolean("dark", false)
            val background = if (dark) Color.rgb(18, 24, 38) else Color.WHITE
            layout.setBackgroundColor(background)
            chatScrollView.setBackgroundColor(background)
            title.setTextColor(if (dark) Color.WHITE else Color.BLACK)
            welcomeText.setTextColor(if (dark) Color.LTGRAY else Color.DKGRAY)
        }

        fun choose(heading: String, key: String, options: Array<String>) {
            android.app.AlertDialog.Builder(this)
                .setTitle(heading)
                .setItems(options) { _, index ->
                    studioPrefs.edit().putString(key, options[index]).apply()
                    applyTheme()
                }
                .show()
        }

        fun showStudioSettings() {
            val items = arrayOf("Light or dark theme", "Image style", "Aspect ratio", "Video length")
            android.app.AlertDialog.Builder(this)
                .setTitle("Studio settings")
                .setItems(items) { _, index ->
                    when (index) {
                        0 -> {
                            val dark = studioPrefs.getBoolean("dark", false)
                            studioPrefs.edit().putBoolean("dark", !dark).apply()
                            applyTheme()
                        }
                        1 -> choose("Image style", "style",
                            arrayOf("Realistic", "Cartoon", "3D", "Poster"))
                        2 -> choose("Aspect ratio", "ratio",
                            arrayOf("1:1", "9:16", "16:9"))
                        3 -> choose("Video length", "length",
                            arrayOf("5 seconds", "15 seconds", "30 seconds", "60 seconds"))
                    }
                }
                .show()
        }

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        listOf(
            "chat" to "💬 Chat",
            "image" to "🖼️ Image",
            "video" to "🎬 Video",
            "image-video" to "🎞️ Image to Video",
            "scripts" to "✍️ Scripts",
            "upload" to "📤 Upload",
            "settings" to "⚙️ Settings"
        ).forEach { (page, symbol) ->
            val button = Button(this).apply {
                text = symbol
                isAllCaps = false
                setOnClickListener {
                    when (page) {
                        "upload" -> openAttachmentPicker()
                        "settings" -> showStudioSettings()
                        else -> {
                            mode = page
                            messageInput.hint = when (page) {
                                "image" -> "Describe your image..."
                                "video" -> "Describe your video..."
                                "image-video" -> "Describe the motion..."
                                "scripts" -> "Script topic..."
                                else -> "Type your message..."
                            }
                            showMessage(messageInput.hint.toString())
                        }
                    }
                }
            }
            tabs.addView(button)
        }

        layout.addView(
            HorizontalScrollView(this).apply { addView(tabs) },
            layout.indexOfChild(welcomeText) + 1
        )
        applyTheme()

setContentView(layout)
initializeTextToSpeech()

    }
private fun loadSubscriptionStatus(
    onResult: (JSONObject?) -> Unit
) {
    val user = auth.currentUser

    if (user == null) {
        onResult(null)
        return
    }

    user.getIdToken(false).addOnCompleteListener { tokenTask ->

        if (!tokenTask.isSuccessful) {
            onResult(null)
            return@addOnCompleteListener
        }

        val token = tokenTask.result?.token

        if (token.isNullOrBlank()) {
            onResult(null)
            return@addOnCompleteListener
        }

        executor.execute {
            var connection: HttpURLConnection? = null

            try {
                connection = URL(
                    "https://mr-update-assistant-ai.onrender.com/subscription/status"
                ).openConnection() as HttpURLConnection

                connection.requestMethod = "GET"
                connection.connectTimeout = 30000
                connection.readTimeout = 30000

                connection.setRequestProperty(
                    "Authorization",
                    "Bearer $token"
                )

                val responseCode = connection.responseCode

                val stream = if (responseCode in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }

                val response = stream.bufferedReader().use {
                    it.readText()
                }

                if (responseCode !in 200..299) {
                    throw Exception("Server error: $responseCode")
                }

                val result = JSONObject(response)

                val owner = result.optBoolean("owner", false)
                val permanent = result.optBoolean("permanent", false)

                permanentOwnerAccess = owner && permanent

                mainHandler.post {
                    onResult(result)
                }

            } catch (_: Exception) {
                mainHandler.post {
                    onResult(null)
                }
            } finally {
                connection?.disconnect()
            }
        }
    }
}

private fun showSubscriptionMenu() {
    loadSubscriptionStatus { result ->

        if (result == null) {
            showMessage("Could not verify subscription status. Please try again.")
            return@loadSubscriptionStatus
        }

        val owner = result.optBoolean("owner", false)
        val permanent = result.optBoolean("permanent", false)

        if (owner && permanent) {
            permanentOwnerAccess = true

            AlertDialog.Builder(this)
                .setTitle("Permanent Owner Access")
                .setMessage(
                    "Your owner account has permanent free access to all Mr.Update Assistant AI features.\n\nNo trial or subscription payment is required."
                )
                .setPositiveButton("OK", null)
                .show()

            return@loadSubscriptionStatus
        }

        val options = arrayOf(
            "Check Subscription Status",
            "Start 24-Hour Free Trial",
            "View Subscription Plans"
        )

        AlertDialog.Builder(this)
            .setTitle("Mr.Update Subscription")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> checkSubscriptionStatus()
                    1 -> startFreeTrial()
                    2 -> loadSubscriptionPlans()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }
}

private fun checkSubscriptionStatus() {
    loadSubscriptionStatus { result ->

        if (result == null) {
            showMessage("Could not check your subscription. Please try again.")
            return@loadSubscriptionStatus
        }

        val owner = result.optBoolean("owner", false)
        val permanent = result.optBoolean("permanent", false)

        val message = when {
            owner && permanent -> {
                permanentOwnerAccess = true
                "Your account has permanent owner access. All app features are available without subscription payments."
            }

            result.optBoolean("active", false) -> {
                val expiry = result.optString("expires_at", "Not specified")
                "Your subscription is active.\nExpires: $expiry"
            }

            !result.optBoolean("trial_used", false) -> {
                "You do not have an active subscription. Your 24-hour free trial is available."
            }

            else -> {
                "You do not have an active subscription. Your free trial has already been used."
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Account Access Status")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }
}
private fun startFreeTrial() {
    val user = auth.currentUser

    if (user == null) {
        showMessage("Please log in again.")
        return
    }

    AlertDialog.Builder(this)
        .setTitle("Start Free Trial")
        .setMessage(
            "You can activate one free trial lasting 24 hours. Would you like to continue?"
        )
        .setPositiveButton("Start Trial") { _, _ ->

            user.getIdToken(false).addOnCompleteListener { tokenTask ->

                if (!tokenTask.isSuccessful) {
                    showMessage("Could not verify your account.")
                    return@addOnCompleteListener
                }

                val token = tokenTask.result?.token

                if (token.isNullOrBlank()) {
                    showMessage("Login token is unavailable.")
                    return@addOnCompleteListener
                }

                executor.execute {
                    var connection: HttpURLConnection? = null

                    try {
                        connection = URL(
                            "https://mr-update-assistant-ai.onrender.com/subscription/trial"
                        ).openConnection() as HttpURLConnection

                        connection.requestMethod = "POST"
                        connection.connectTimeout = 30000
                        connection.readTimeout = 30000
                        connection.doOutput = true

                        connection.setRequestProperty(
                            "Authorization",
                            "Bearer $token"
                        )

                        connection.setRequestProperty(
                            "Content-Type",
                            "application/json"
                        )

                        connection.outputStream.use {
                            it.write("{}".toByteArray(Charsets.UTF_8))
                        }

                        val responseCode = connection.responseCode

                        val stream = if (responseCode in 200..299) {
                            connection.inputStream
                        } else {
                            connection.errorStream
                        }

                        val response = stream.bufferedReader().use {
                            it.readText()
                        }

                        if (responseCode !in 200..299) {
                            throw Exception(
                                "Trial could not be activated. Server response: $response"
                            )
                        }

                        mainHandler.post {
                            AlertDialog.Builder(this)
                                .setTitle("Free Trial Activated")
                                .setMessage(
                                    "Your 24-hour free trial has been activated. Enjoy using Mr.Update Assistant AI!"
                                )
                                .setPositiveButton("OK", null)
                                .show()
                        }

                    } catch (e: Exception) {
                        mainHandler.post {
                            showMessage(
                                e.localizedMessage ?: "Could not start your free trial."
                            )
                        }
                    } finally {
                        connection?.disconnect()
                    }
                }
            }
        }
        .setNegativeButton("Cancel", null)
        .show()
}
private fun loadSubscriptionPlans() {
    val plans = arrayOf(
        "24 Hours — UGX 1,000",
        "7 Days — UGX 3,000",
        "14 Days — UGX 5,000",
        "30 Days — UGX 10,000"
    )

    val planCodes = arrayOf(
        "day",
        "week",
        "fortnight",
        "month"
    )

    AlertDialog.Builder(this)
        .setTitle("Choose Your Subscription")
        .setItems(plans) { _, which ->
            chooseSubscriptionPlan(
                planCodes[which],
                plans[which]
            )
        }
        .setNegativeButton("Cancel", null)
        .show()
}
private fun chooseSubscriptionPlan(
    planCode: String,
    planName: String
) {
    val phoneInput = EditText(this).apply {
        hint = "e.g. 07XXXXXXXX"
        inputType = android.text.InputType.TYPE_CLASS_PHONE
        setSingleLine(true)
    }

    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(4))
        addView(phoneInput)
    }

    AlertDialog.Builder(this)
        .setTitle("Payment Details")
        .setMessage(
            "Selected plan: $planName\nEnter your MTN or Airtel mobile money number."
        )
        .setView(container)
        .setPositiveButton("Continue") { _, _ ->
            val phone = phoneInput.text.toString().trim()

            if (phone.isBlank()) {
                showMessage("Please enter your mobile money number.")
            } else {
                createSubscriptionCheckout(planCode, phone)
            }
        }
        .setNegativeButton("Cancel", null)
        .show()
}
private fun createSubscriptionCheckout(
    planCode: String,
    phone: String
) {
    val user = auth.currentUser

    if (user == null) {
        showMessage("Please log in again.")
        return
    }

    showMessage("Preparing payment. Please wait...")

    user.getIdToken(false).addOnCompleteListener { tokenTask ->

        if (!tokenTask.isSuccessful) {
            showMessage("Could not verify your account.")
            return@addOnCompleteListener
        }

        val token = tokenTask.result?.token

        if (token.isNullOrBlank()) {
            showMessage("Login token is unavailable.")
            return@addOnCompleteListener
        }

        executor.execute {
            var connection: HttpURLConnection? = null

            try {
                connection = URL(
                    "https://mr-update-assistant-ai.onrender.com/subscription/checkout"
                ).openConnection() as HttpURLConnection

                connection.requestMethod = "POST"
                connection.connectTimeout = 30000
                connection.readTimeout = 60000
                connection.doOutput = true

                connection.setRequestProperty(
                    "Authorization",
                    "Bearer $token"
                )

                connection.setRequestProperty(
                    "Content-Type",
                    "application/json"
                )

                val request = JSONObject().apply {
                    put("plan_code", planCode)
                    put("phone", phone)
                }

                connection.outputStream.use {
                    it.write(request.toString().toByteArray(Charsets.UTF_8))
                }

                val responseCode = connection.responseCode

                val stream = if (responseCode in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }

                val responseText = stream.bufferedReader().use {
                    it.readText()
                }

                if (responseCode !in 200..299) {
                    throw Exception("Checkout request failed: $responseText")
                }

                val result = JSONObject(responseText)
                val checkoutUrl = result.optString("checkout_url", "")

                if (checkoutUrl.isBlank()) {
                    throw Exception("The payment link was not received.")
                }

                mainHandler.post {
                    AlertDialog.Builder(this)
                        .setTitle("Continue to Payment")
                        .setMessage(
                            "Your checkout has been prepared.\n\n" +
                            "Payment is currently in test mode. Do not make a real payment."
                        )
                        .setPositiveButton("Open Checkout") { _, _ ->
                            try {
                                val intent = Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse(checkoutUrl)
                                )
                                startActivity(intent)
                            } catch (_: Exception) {
                                showMessage("Could not open the payment page.")
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }

            } catch (e: Exception) {
                mainHandler.post {
                    showMessage(
                        e.localizedMessage ?: "Could not prepare checkout."
                    )
                }
            } finally {
                connection?.disconnect()
            }
        }
    }
}


    private fun saveCurrentChat() {
        if (conversationHistory.isEmpty()) return
        if (!::chatPreferences.isInitialized) return

        val messages = JSONArray()
        conversationHistory.forEach { message ->
            messages.put(JSONObject(message.toString()))
        }

        val firstUserMessage = conversationHistory.firstOrNull {
            it.optString("role") == "user"
        }?.optString("content") ?: "New conversation"

        val title = if (firstUserMessage.length > 35) {
            firstUserMessage.take(35) + "..."
        } else {
            firstUserMessage
        }

        val chat = JSONObject().apply {
            put("id", currentChatId)
            put("title", title)
            put("messages", messages)
            put("updated", System.currentTimeMillis())
        }

        val existingIndex = savedChats.indexOfFirst {
            it.optString("id") == currentChatId
        }

        if (existingIndex >= 0) {
            savedChats[existingIndex] = chat
        } else {
            savedChats.add(chat)
        }

        saveChats()
    }

    private fun startNewChat() {
        saveCurrentChat()

        currentChatId = UUID.randomUUID().toString()
        conversationHistory.clear()
        chatMessagesLayout.removeAllViews()

        addChatBubble(
            "Ms.Update",
            "Hello! How can I help you today?",
            false
        )
    }

    private fun showChatHistory() {
        saveCurrentChat()

        if (savedChats.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Chat History")
                .setMessage("You don't have any saved conversations yet.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val chats = savedChats.sortedByDescending {
            it.optLong("updated")
        }

        val titles = chats.map {
            it.optString("title", "New conversation")
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Your Chat History")
            .setItems(titles) { _, which ->
                openSavedChat(chats[which])
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openSavedChat(chat: JSONObject) {
        saveCurrentChat()

        currentChatId = chat.optString("id")
        conversationHistory.clear()
        chatMessagesLayout.removeAllViews()

        val messages = chat.optJSONArray("messages") ?: JSONArray()

        for (i in 0 until messages.length()) {
            val message = messages.optJSONObject(i) ?: continue

            val role = message.optString("role")
            val content = message.optString("content")

            if (content.isBlank()) continue

            conversationHistory.add(JSONObject(message.toString()))

            if (role == "user") {
                addChatBubble("You", content, true)
            } else {
                addChatBubble("Ms.Update", content, false)
            }
        }
    }

    private fun clearCurrentChat() {
        AlertDialog.Builder(this)
            .setTitle("Clear Current Chat")
            .setMessage(
                "Are you sure you want to clear this conversation? " +
                "This will remove it from your chat history."
            )
            .setPositiveButton("Clear") { _, _ ->
                savedChats.removeAll {
                    it.optString("id") == currentChatId
                }
                saveChats()

                currentChatId = UUID.randomUUID().toString()
                conversationHistory.clear()
                chatMessagesLayout.removeAllViews()

                addChatBubble(
                    "Ms.Update",
                    "Hello! How can I help you today?",
                    false
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
private fun initializeTextToSpeech() {
    if (ttsReady && textToSpeech != null) {
        val requestedLocale = when (selectedVoiceLanguage) {
            "lug" -> Locale("lg")
            "xog" -> Locale("xog")
            else -> Locale.ENGLISH
        }

        var result = textToSpeech?.setLanguage(requestedLocale)
            ?: TextToSpeech.LANG_NOT_SUPPORTED

        if (result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            result = textToSpeech?.setLanguage(Locale.ENGLISH)
                ?: TextToSpeech.LANG_NOT_SUPPORTED
        }

        ttsReady = result != TextToSpeech.LANG_MISSING_DATA &&
                result != TextToSpeech.LANG_NOT_SUPPORTED

        if (!ttsReady) {
            welcomeText.text = "Please install an Android text-to-speech voice."
        }

        return
    }

    if (ttsInitializing) return

    ttsInitializing = true
    ttsReady = false

    textToSpeech = TextToSpeech(this) { status ->
        ttsInitializing = false

        if (status == TextToSpeech.SUCCESS) {
            val requestedLocale = when (selectedVoiceLanguage) {
                "lug" -> Locale("lg")
                "xog" -> Locale("xog")
                else -> Locale.ENGLISH
            }

            var result = textToSpeech?.setLanguage(requestedLocale)
                ?: TextToSpeech.LANG_NOT_SUPPORTED

            if (result == TextToSpeech.LANG_MISSING_DATA ||
                result == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                result = textToSpeech?.setLanguage(Locale.ENGLISH)
                    ?: TextToSpeech.LANG_NOT_SUPPORTED
            }

            ttsReady = result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED

            if (!ttsReady) {
                welcomeText.text =
                    "Please install or enable an Android text-to-speech voice."
            }

            textToSpeech?.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        ttsSpeaking = true
                    }

                    override fun onDone(utteranceId: String?) {
                        ttsSpeaking = false
                        mainHandler.post {
                            voiceProcessing = false
                            if (voiceActive && !voiceProcessing) {
                                welcomeText.text =
                                    "Ms.Update is listening. You can speak."
                            }
                        }
                    }

                    override fun onError(utteranceId: String?) {
                        ttsSpeaking = false
                        mainHandler.post {
                            voiceProcessing = false
                            if (voiceActive) {
                                welcomeText.text =
                                    "Voice output failed. You can speak again."
                            }
                        }
                    }
                }
            )
        } else {
            ttsReady = false
            ttsSpeaking = false
            welcomeText.text = "Speech output could not start."
        }
    }
}



    

private fun showSettingsMenu() {
    val options = arrayOf(
        "New Chat",
        "Chat History",
        "Clear Current Chat",
        "Subscription & Plans",
        "Change Voice Language",
        "Logout"
    )

    AlertDialog.Builder(this)
        .setTitle("Mr.Update Settings")
        .setItems(options) { _, which ->
            when (which) {
                0 -> startNewChat()
                1 -> showChatHistory()
                2 -> clearCurrentChat()
                3 -> showSubscriptionMenu()
                4 -> {
                    voiceLanguagePreferences.edit()
                        .remove("language")
                        .apply()

                    chooseVoiceLanguage { }
                }
                
                5 -> {
                    auth.signOut()
                    conversationHistory.clear()
                    showAuthScreen()
                }
            }
        }
        .show()
}
private fun chooseVoiceLanguage(onSelected: () -> Unit) {
    val savedLanguage = voiceLanguagePreferences.getString("language", null)

    if (savedLanguage != null) {
        selectedVoiceLanguage = savedLanguage
        initializeTextToSpeech()
        onSelected()
        return
    }

    val languages = arrayOf("English", "Luganda", "Lusoga")
    val languageCodes = arrayOf("eng", "lug", "xog")

    AlertDialog.Builder(this)
        .setTitle("Choose Voice Assistant Language")
        .setItems(languages) { _, which ->
            selectedVoiceLanguage = languageCodes[which]

            voiceLanguagePreferences.edit()
                .putString("language", selectedVoiceLanguage)
                .apply()

            initializeTextToSpeech()
            onSelected()
        }
        .setCancelable(false)
        .show()
}


    

    private fun startVoiceSession() {
    chooseVoiceLanguage {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO),
                AUDIO_REQUEST_CODE
            )
            return@chooseVoiceLanguage
        }

        window.addFlags(
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )

        voiceActive = true
        voiceProcessing = false
        interruptionDetected = false
        voiceButton.isEnabled = false
        stopVoiceButton.visibility = View.VISIBLE

        welcomeText.text = "Ms.Update is listening. Speak now."

        startAudioCapture()
    }
}

    
private fun startAudioCapture() {
    if (!voiceActive || audioRecord != null) return

    try {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        if (minBuffer <= 0) {
            throw Exception("Audio recording is not supported.")
        }

        val bufferSize = maxOf(minBuffer * 2, 8192)

        var recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()

            recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw Exception("Could not initialize the microphone.")
        }

        audioRecord = recorder

        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)
            echoCanceler?.enabled = true
        }

        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)
            noiseSuppressor?.enabled = true
        }

        if (AutomaticGainControl.isAvailable()) {
            gainControl = AutomaticGainControl.create(recorder.audioSessionId)
            gainControl?.enabled = true
        }

        recorder.startRecording()

        audioThread = Thread {
            val buffer = ByteArray(4096)
            val speechBuffer = ByteArrayOutputStream()

            var speechStarted = false
            var silenceDuration = 0
            var speechDuration = 0

            val silenceLimit = 900
            val minimumSpeechDuration = 350
            val maximumSpeechDuration = 12000
            val volumeThreshold = 650.0

            try {
                while (voiceActive && audioRecord === recorder) {
                    val bytesRead = recorder.read(buffer, 0, buffer.size)

                    if (bytesRead <= 0) continue

                    if (voiceProcessing || ttsSpeaking) {
                        speechBuffer.reset()
                        speechStarted = false
                        silenceDuration = 0
                        speechDuration = 0
                        continue
                    }

                    val frameDuration = bytesRead / 32
                    val volume = getAudioRms(buffer, bytesRead)

                    if (volume >= volumeThreshold) {
                        speechStarted = true
                        silenceDuration = 0
                        speechDuration += frameDuration
                        speechBuffer.write(buffer, 0, bytesRead)
                    } else if (speechStarted) {
                        silenceDuration += frameDuration
                        speechBuffer.write(buffer, 0, bytesRead)
                    }

                    val reachedSilence =
                        speechStarted && silenceDuration >= silenceLimit

                    val reachedMaximum =
                        speechStarted && speechDuration >= maximumSpeechDuration

                    if (reachedSilence || reachedMaximum) {
                        val recordedSpeech = speechBuffer.toByteArray()

                        speechBuffer.reset()
                        speechStarted = false
                        silenceDuration = 0
                        speechDuration = 0

                        if (recordedSpeech.size >= minimumSpeechDuration * 32) {
                            transcribeVoiceSegment(recordedSpeech)
                        }
                    }
                }
            } catch (e: Exception) {
                if (voiceActive) {
                    mainHandler.post {
                        if (voiceActive) {
                            stopVoiceSession()
                            welcomeText.text =
                                "Microphone error. Please start Voice Assistant again."
                        }
                    }
                }
            }
        }.also {
            it.name = "MrUpdate-Voice-Recording"
            it.start()
        }

    } catch (e: Exception) {
        audioRecord?.let {
            try {
                it.release()
            } catch (_: Exception) {
            }
        }

        audioRecord = null

        mainHandler.post {
            stopVoiceSession()
            welcomeText.text =
                "Could not start the microphone. Please try again."
        }
    }
}


private fun startVoiceNoteRecording() {
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
        requestPermissions(
            arrayOf(Manifest.permission.RECORD_AUDIO),
            VOICE_NOTE_REQUEST_CODE
        )
        return
    }

    if (voiceNoteRecording) return

    stopVoiceSession()
    pendingVoiceNoteText = ""

    synchronized(voiceNoteAudio) {
        voiceNoteAudio.reset()
    }

    voiceNotePreview.visibility = View.GONE
    sendVoiceNoteButton.visibility = View.GONE
    cancelVoiceNoteButton.visibility = View.GONE

    try {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        if (minBuffer <= 0) {
            throw IOException("This phone does not support voice recording.")
        }

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, SAMPLE_RATE)
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IOException("The microphone could not be initialized.")
        }

        voiceNoteRecorder = recorder
        recorder.startRecording()

        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            recorder.release()
            voiceNoteRecorder = null
            throw IOException("The microphone did not start recording.")
        }

        voiceNoteRecording = true
        recordVoiceNoteButton.text = "🔴"
        recordVoiceNoteButton.isEnabled = true

        welcomeText.text =
            "Recording your voice note. Release the button to send it to Ms.Update."

        voiceNoteThread = Thread {
            val buffer = ByteArray(4096)

            try {
                while (
                    voiceNoteRecording &&
                    !Thread.currentThread().isInterrupted
                ) {
                    val count = recorder.read(buffer, 0, buffer.size)

                    if (count > 0) {
                        synchronized(voiceNoteAudio) {
                            voiceNoteAudio.write(buffer, 0, count)
                        }
                    } else {
                        break
                    }
                }
            } catch (e: Exception) {
                if (voiceNoteRecording) {
                    mainHandler.post {
                        showMessage(
                            e.localizedMessage
                                ?: "Voice recording stopped unexpectedly."
                        )
                    }
                }
            }
        }.apply {
            name = "MrUpdateVoiceNoteRecorder"
            start()
        }

    } catch (e: Exception) {
        voiceNoteRecording = false

        try {
            voiceNoteRecorder?.release()
        } catch (_: Exception) {}

        voiceNoteRecorder = null
        recordVoiceNoteButton.isEnabled = true
        recordVoiceNoteButton.text = "🎙"

        showMessage(
            e.localizedMessage ?: "Could not start voice-note recording."
        )
    }
}

    private fun finishVoiceNoteRecording(showPreview: Boolean) {
    if (!voiceNoteRecording) return

    voiceNoteRecording = false

    val recorder = voiceNoteRecorder
    voiceNoteRecorder = null

    try {
        if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            recorder.stop()
        }
    } catch (_: Exception) {}

    try {
        recorder?.release()
    } catch (_: Exception) {}

    try {
        voiceNoteThread?.join(1000)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    }

    voiceNoteThread = null

    recordVoiceNoteButton.text = "🎙"

    if (!showPreview) {
        synchronized(voiceNoteAudio) {
            voiceNoteAudio.reset()
        }
        return
    }

    val pcmAudio = synchronized(voiceNoteAudio) {
        voiceNoteAudio.toByteArray()
    }

    synchronized(voiceNoteAudio) {
        voiceNoteAudio.reset()
    }

    if (pcmAudio.size < SAMPLE_RATE / 4) {
        showMessage("The voice note is too short. Please record again.")
        return
    }

    recordVoiceNoteButton.isEnabled = false
    welcomeText.text = "Sending your voice note for online transcription..."

    transcribeVoiceNoteAudio(pcmAudio)
}

private fun transcribeVoiceNoteAudio(pcmAudio: ByteArray) {
    if (pcmAudio.size > 20 * 1024 * 1024 - 44) {
        recordVoiceNoteButton.isEnabled = true
        showMessage("This recording is too large. Please record a shorter voice note.")
        return
    }

    val user = auth.currentUser

    if (user == null) {
        recordVoiceNoteButton.isEnabled = true
        showMessage("Please sign in again before sending a voice note.")
        return
    }

    user.getIdToken(false).addOnCompleteListener { tokenTask ->

        if (!tokenTask.isSuccessful) {
            recordVoiceNoteButton.isEnabled = true
            showMessage("Could not verify your account. Please try again.")
            return@addOnCompleteListener
        }

        val idToken = tokenTask.result?.token

        if (idToken.isNullOrBlank()) {
            recordVoiceNoteButton.isEnabled = true
            showMessage("Your login token is unavailable. Please sign in again.")
            return@addOnCompleteListener
        }

        Thread {
            var connection: HttpURLConnection? = null

            try {
                val wavBuffer = ByteArrayOutputStream()
                val wavOutput = DataOutputStream(wavBuffer)

                fun writeIntLE(value: Int) {
                    wavOutput.writeByte(value and 0xff)
                    wavOutput.writeByte((value shr 8) and 0xff)
                    wavOutput.writeByte((value shr 16) and 0xff)
                    wavOutput.writeByte((value shr 24) and 0xff)
                }

                fun writeShortLE(value: Int) {
                    wavOutput.writeByte(value and 0xff)
                    wavOutput.writeByte((value shr 8) and 0xff)
                }

                wavOutput.writeBytes("RIFF")
                writeIntLE(pcmAudio.size + 36)
                wavOutput.writeBytes("WAVE")
                wavOutput.writeBytes("fmt ")
                writeIntLE(16)
                writeShortLE(1)
                writeShortLE(1)
                writeIntLE(SAMPLE_RATE)
                writeIntLE(SAMPLE_RATE * 2)
                writeShortLE(2)
                writeShortLE(16)
                wavOutput.writeBytes("data")
                writeIntLE(pcmAudio.size)
                wavOutput.write(pcmAudio)
                wavOutput.flush()

                val wavBytes = wavBuffer.toByteArray()
                val boundary = "MrUpdate" + UUID.randomUUID().toString()

                connection = URL(
                    "https://mr-update-assistant-ai.onrender.com/speech/transcribe"
                ).openConnection() as HttpURLConnection

                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.connectTimeout = 30000
                connection.readTimeout = 120000

                connection.setRequestProperty(
                    "Authorization",
                    "Bearer $idToken"
                )

                connection.setRequestProperty(
                    "Content-Type",
                    "multipart/form-data; boundary=$boundary"
                )

                DataOutputStream(connection.outputStream).use { output ->

                    output.writeBytes("--$boundary\r\n")
                    output.writeBytes(
                        "Content-Disposition: form-data; name=\"language\"\r\n\r\n"
                    )
                    output.writeBytes("$selectedVoiceLanguage\r\n")

                    output.writeBytes("--$boundary\r\n")
                    output.writeBytes(
                        "Content-Disposition: form-data; name=\"file\"; filename=\"voice-note.wav\"\r\n"
                    )
                    output.writeBytes("Content-Type: audio/wav\r\n\r\n")
                    output.write(wavBytes)
                    output.writeBytes("\r\n")
                    output.writeBytes("--$boundary--\r\n")
                    output.flush()
                }

                val responseCode = connection.responseCode

                val responseText = if (responseCode in 200..299) {
                    connection.inputStream.bufferedReader().use {
                        it.readText()
                    }
                } else {
                    connection.errorStream?.bufferedReader()?.use {
                        it.readText()
                    } ?: "HTTP $responseCode"
                }

                if (responseCode !in 200..299) {
                    throw IOException(
                        "Transcription failed (HTTP $responseCode): ${responseText.take(250)}"
                    )
                }

                val responseJson = JSONObject(responseText)
                val transcription = responseJson
                    .optString("transcription")
                    .trim()

                if (!responseJson.optBoolean("success") ||
                    transcription.isBlank()
                ) {
                    throw IOException("No speech was detected. Please try again.")
                }

                runOnUiThread {
                    pendingVoiceNoteText = transcription
                    recordVoiceNoteButton.isEnabled = true
                    sendVoiceNote()
                }

            } catch (e: Exception) {
                runOnUiThread {
                    recordVoiceNoteButton.isEnabled = true
                    showMessage(
                        e.localizedMessage
                            ?: "Online voice transcription failed. Please try again."
                    )
                }
            } finally {
                connection?.disconnect()
            }

        }.start()
    }
}


    private fun sendVoiceNote() {
        val message = pendingVoiceNoteText.trim()

        if (message.isBlank()) {
            showMessage("There is no recognized voice note to send.")
            return
        }

        recordVoiceNoteButton.isEnabled = false
        sendVoiceNoteButton.isEnabled = false
        cancelVoiceNoteButton.isEnabled = false

        welcomeText.text = "Sending your voice note to Ms.Update..."

        sendMessageToAI(message) { _ ->
            pendingVoiceNoteText = ""

            voiceNotePreview.visibility = View.GONE
            sendVoiceNoteButton.visibility = View.GONE
            cancelVoiceNoteButton.visibility = View.GONE

            sendVoiceNoteButton.isEnabled = true
            cancelVoiceNoteButton.isEnabled = true
            recordVoiceNoteButton.isEnabled = true
            recordVoiceNoteButton.text = "🎙"
        }
    }

    private fun cancelVoiceNote() {
        if (voiceNoteRecording) {
            finishVoiceNoteRecording(false)
        }

        pendingVoiceNoteText = ""

        if (::voiceNotePreview.isInitialized) {
            voiceNotePreview.visibility = View.GONE
        }

        if (::sendVoiceNoteButton.isInitialized) {
            sendVoiceNoteButton.visibility = View.GONE
            sendVoiceNoteButton.isEnabled = true
        }

        if (::cancelVoiceNoteButton.isInitialized) {
            cancelVoiceNoteButton.visibility = View.GONE
            cancelVoiceNoteButton.isEnabled = true
        }

        if (::recordVoiceNoteButton.isInitialized) {
            recordVoiceNoteButton.isEnabled = true
        }

        if (::welcomeText.isInitialized) {
            welcomeText.text = "Voice note cancelled."
        }
    }

    
    private fun createVoiceWav(pcmAudio: ByteArray): ByteArray {
    val output = ByteArrayOutputStream()

    fun writeIntLE(value: Int) {
        output.write(value and 0xff)
        output.write((value shr 8) and 0xff)
        output.write((value shr 16) and 0xff)
        output.write((value shr 24) and 0xff)
    }

    fun writeShortLE(value: Int) {
        output.write(value and 0xff)
        output.write((value shr 8) and 0xff)
    }

    output.write("RIFF".toByteArray(Charsets.US_ASCII))
    writeIntLE(pcmAudio.size + 36)
    output.write("WAVE".toByteArray(Charsets.US_ASCII))
    output.write("fmt ".toByteArray(Charsets.US_ASCII))
    writeIntLE(16)
    writeShortLE(1)
    writeShortLE(1)
    writeIntLE(16000)
    writeIntLE(32000)
    writeShortLE(2)
    writeShortLE(16)
    output.write("data".toByteArray(Charsets.US_ASCII))
    writeIntLE(pcmAudio.size)
    output.write(pcmAudio)

    return output.toByteArray()
}
private fun getAudioRms(audio: ByteArray, length: Int): Double {
    var sum = 0.0
    var samples = 0

    var i = 0
    while (i + 1 < length) {
        val sample = (
            (audio[i].toInt() and 0xff) or
            (audio[i + 1].toInt() shl 8)
        ).toShort().toInt()

        sum += sample.toDouble() * sample.toDouble()
        samples++
        i += 2
    }

    return if (samples == 0) 0.0 else kotlin.math.sqrt(sum / samples)
}
private fun transcribeVoiceSegment(pcmAudio: ByteArray) {
    if (!voiceActive || voiceSegmentUploading || pcmAudio.isEmpty()) return

    voiceSegmentUploading = true
    voiceProcessing = true

    val user = auth.currentUser
    if (user == null) {
        voiceSegmentUploading = false
        voiceProcessing = false
        return
    }

    user.getIdToken(false).addOnCompleteListener { task ->
        if (!task.isSuccessful || task.result?.token == null) {
            voiceSegmentUploading = false
            voiceProcessing = false
            mainHandler.post {
                welcomeText.text = "Voice connection failed. Please try again."
            }
            return@addOnCompleteListener
        }

        val token = task.result!!.token!!

        voiceAsrExecutor.execute {
            var connection: HttpURLConnection? = null

            try {
                val boundary = "----MrUpdateVoice${System.currentTimeMillis()}"
                val wavAudio = createVoiceWav(pcmAudio)

                connection = URL(
                    "https://mr-update-assistant-ai.onrender.com/speech/transcribe"
                ).openConnection() as HttpURLConnection

                connection.requestMethod = "POST"
                connection.connectTimeout = 30000
                connection.readTimeout = 60000
                connection.doOutput = true
                connection.setRequestProperty(
                    "Authorization",
                    "Bearer $token"
                )
                connection.setRequestProperty(
                    "Content-Type",
                    "multipart/form-data; boundary=$boundary"
                )

                val output = DataOutputStream(connection.outputStream)

                output.writeBytes("--$boundary\r\n")
                output.writeBytes(
                    "Content-Disposition: form-data; name=\"language\"\r\n\r\n"
                )
                output.writeBytes("$selectedVoiceLanguage\r\n")

                output.writeBytes("--$boundary\r\n")
                output.writeBytes(
                    "Content-Disposition: form-data; name=\"file\"; filename=\"voice-assistant.wav\"\r\n"
                )
                output.writeBytes("Content-Type: audio/wav\r\n\r\n")
                output.write(wavAudio)
                output.writeBytes("\r\n--$boundary--\r\n")
                output.flush()
                output.close()

                val responseCode = connection.responseCode
                val responseStream =
                    if (responseCode in 200..299) {
                        connection.inputStream
                    } else {
                        connection.errorStream
                    }

                val responseText = responseStream
                    ?.bufferedReader()
                    ?.use { it.readText() }
                    ?: ""

                if (responseCode !in 200..299) {
                    throw Exception("Transcription request failed: HTTP $responseCode")
                }

                val json = org.json.JSONObject(responseText)
                val spokenText = json.optString("transcription", "").trim()

                if (!json.optBoolean("success", false) || spokenText.isEmpty()) {
                    throw Exception("No speech was recognized.")
                }

                mainHandler.post {
                    voiceSegmentUploading = false
                    voiceProcessing = false

                    if (voiceActive) {
                        handleRecognizedSpeech(spokenText)
                    }
                }

            } catch (e: Exception) {
                mainHandler.post {
                    voiceSegmentUploading = false
                    voiceProcessing = false

                    if (voiceActive) {
                        welcomeText.text = "I couldn't process that speech. Please try again."
                    }
                }
            } finally {
                connection?.disconnect()
            }
        }
    }
}

    private fun handleRecognizedSpeech(spokenText: String) {
    if (!voiceActive || voiceProcessing) return

    voiceProcessing = true
    interruptionDetected = false
    ttsSpeaking = false

    mainHandler.post {
        textToSpeech?.stop()

        if (voiceActive) {
            sendVoiceMessage(spokenText)
        }
    }
}

    
private fun sendVoiceMessage(message: String) {
    welcomeText.text = "Ms.Update is thinking..."
    voiceProcessing = true

    sendMessageToAI(message) { reply ->
        if (voiceActive) {
            voiceProcessing = true
            interruptionDetected = false
            speakReply(reply)
        }
    }
}


    private fun speakReply(reply: String) {
        if (!voiceActive) return

        if (!ttsReady || textToSpeech == null) {
            welcomeText.text = "Voice output is unavailable."
            voiceProcessing = false
            return
        }

        welcomeText.text = "Ms.Update is speaking..."

        textToSpeech?.speak(
            reply,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "SHERINAH_REPLY"
        )
    }

    
private fun stopAudioCapture() {
    voiceActive = false
    voiceSegmentUploading = false
    voiceProcessing = false

    try {
        audioRecord?.stop()
    } catch (_: Exception) {}

    try {
        audioThread?.interrupt()
        audioThread?.join(400)
    } catch (_: Exception) {}

    audioThread = null

    try { echoCanceler?.release() } catch (_: Exception) {}
    try { noiseSuppressor?.release() } catch (_: Exception) {}
    try { gainControl?.release() } catch (_: Exception) {}

    echoCanceler = null
    noiseSuppressor = null
    gainControl = null

    try {
        audioRecord?.release()
    } catch (_: Exception) {}

    audioRecord = null
}

    private fun stopVoiceSession() {
    	window.clearFlags(
    android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
)
        voiceActive = false
        voiceProcessing = false
        interruptionDetected = false
        ttsSpeaking = false

        textToSpeech?.stop()
        stopAudioCapture()

        if (::voiceButton.isInitialized) {
            voiceButton.isEnabled = true
        }

        if (::stopVoiceButton.isInitialized) {
            stopVoiceButton.visibility = View.GONE
        }
    }

   
private fun generateImage(prompt: String, onComplete: () -> Unit) {
    addChatBubble("You", prompt, true)
    welcomeText.text = "Creating your image..."

    fun fail(text: String) {
        runOnUiThread {
            showMessage(text)
            welcomeText.text = "Ready"
            onComplete()
        }
    }

    val user = auth.currentUser
    if (user == null) {
        fail("Please log in again.")
        return
    }

    user.getIdToken(false).addOnCompleteListener { task ->
        val token = if (task.isSuccessful) task.result?.token else null
        if (token == null) {
            fail("Could not verify your login.")
            return@addOnCompleteListener
        }

        executor.execute {
            var connection: HttpURLConnection? = null
            try {
                connection = URL("https://mr-update-assistant-ai.onrender.com/image")
                    .openConnection() as HttpURLConnection
                connection.requestMethod = "POST"
                connection.connectTimeout = 60000
                connection.readTimeout = 90000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.outputStream.use {
                    it.write(JSONObject().put("prompt", prompt).toString().toByteArray(Charsets.UTF_8))
                }

                val ok = connection.responseCode in 200..299
                val stream = if (ok) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() } ?: ""

                if (!ok) {
                    fail(JSONObject(body).optString("detail", "Image request failed."))
                } else {
                    val bytes = android.util.Base64.decode(
                        JSONObject(body).getString("image"),
                        android.util.Base64.DEFAULT
                    )
                    val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

                    runOnUiThread {
                        chatMessagesLayout.addView(
                            ImageView(this).apply {
                                setImageBitmap(bitmap)
                                adjustViewBounds = true
                                setOnLongClickListener {
                                    imageToSave = bitmap
                                    startActivityForResult(
                                        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                            addCategory(Intent.CATEGORY_OPENABLE)
                                            type = "image/jpeg"
                                            putExtra(
                                                Intent.EXTRA_TITLE,
                                                "mr-update-${System.currentTimeMillis()}.jpg"
                                            )
                                        },
                                        7001
                                    )
                                    true
                                }
                            },
                            LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            )
                        )
                        chatMessagesLayout.addView(
                            Button(this).apply {
                                text = "⬇️ Download"
                                isAllCaps = false
                                setOnClickListener {
                                    imageToSave = bitmap
                                    startActivityForResult(
                                        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                            addCategory(Intent.CATEGORY_OPENABLE)
                                            type = "image/jpeg"
                                            putExtra(
                                                Intent.EXTRA_TITLE,
                                                "mr-update-${System.currentTimeMillis()}.jpg"
                                            )
                                        },
                                        7001
                                    )
                                }
                            }
                        )
                        chatScrollView.post { chatScrollView.fullScroll(View.FOCUS_DOWN) }
                        welcomeText.text = "Ready"
                        onComplete()
                    }
                }
            } catch (e: Exception) {
                fail("Could not get the image. Try again.")
            } finally {
                connection?.disconnect()
            }
        }
    }
}

private fun sendMessageToAI(
    message: String,
    onComplete: (String) -> Unit
) {
    runOnUiThread {
        addChatBubble("You", message, true)
        welcomeText.text = "Ms.Update is thinking..."
    }

    val user = auth.currentUser

    if (user == null) {
        runOnUiThread {
            showMessage("Please log in again.")
            welcomeText.text = "Login required."
            onComplete("")
        }
        return
    }

    user.getIdToken(false).addOnCompleteListener { tokenTask ->

        if (!tokenTask.isSuccessful) {
            runOnUiThread {
                showMessage("Could not verify your login. Please try again.")
                welcomeText.text = "Authentication problem."
                onComplete("")
            }
            return@addOnCompleteListener
        }

        val idToken = tokenTask.result?.token

        if (idToken.isNullOrBlank()) {
            runOnUiThread {
                showMessage("Your login token is unavailable.")
                welcomeText.text = "Authentication problem."
                onComplete("")
            }
            return@addOnCompleteListener
        }

        executor.execute {
            var connection: HttpURLConnection? = null

            try {
                connection = URL(
                    "https://mr-update-assistant-ai.onrender.com/chat"
                ).openConnection() as HttpURLConnection

                connection.requestMethod = "POST"
                connection.connectTimeout = 30000
                connection.readTimeout = 60000
                connection.doOutput = true

                connection.setRequestProperty(
                    "Content-Type",
                    "application/json"
                )

                connection.setRequestProperty(
                    "Authorization",
                    "Bearer $idToken"
                )

                val responseLanguage = when (selectedVoiceLanguage) {
    "lug" -> "Luganda"
    "xog" -> "Lusoga"
    else -> "English"
}

val languageInstruction =
    "Reply in $responseLanguage. Keep your response in this language unless the user requests another language."

val json = JSONObject().put(
    "message",
    "$languageInstruction\n\nUser message:\n$message"
)
                val historyJson = JSONArray()

                synchronized(conversationHistory) {
                    conversationHistory.takeLast(20).forEach {
                        historyJson.put(it)
                    }
                }

                json.put("history", historyJson)

                connection.outputStream.use {
                    it.write(json.toString().toByteArray(Charsets.UTF_8))
                }

                val responseCode = connection.responseCode

                val stream = if (responseCode in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }

                val responseText = stream?.bufferedReader()?.use {
                    it.readText()
                } ?: ""

                // Handle accounts without an active subscription.
                if (responseCode == 403) {
                    val detail = try {
                        JSONObject(responseText).optString(
                            "detail",
                            ""
                        )
                    } catch (_: Exception) {
                        ""
                    }

                    val errorReply = if (detail.isNotBlank()) {
                        detail
                    } else {
                        "Your subscription is not active. Please start your free trial or subscribe to continue chatting."
                    }

                    runOnUiThread {
                        addChatBubble("Ms.Update", errorReply, false)
                        welcomeText.text = "Subscription required."
                        onComplete(errorReply)
                    }

                    return@execute
                }

                // Handle expired or invalid login sessions.
                if (responseCode == 401) {
                    val errorReply =
                        "Your login session has expired. Please log in again."

                    runOnUiThread {
                        addChatBubble("Ms.Update", errorReply, false)
                        welcomeText.text = "Login required."
                        onComplete(errorReply)
                    }

                    return@execute
                }

                if (responseCode !in 200..299) {
                    val errorReply =
                        "The server could not process your request. Please try again later."

                    runOnUiThread {
                        addChatBubble("Ms.Update", errorReply, false)
                        welcomeText.text = "Server problem."
                        onComplete(errorReply)
                    }

                    return@execute
                }

                val reply = JSONObject(responseText).optString(
                    "reply",
                    "No response received."
                )

                synchronized(conversationHistory) {
                    conversationHistory.add(
                        JSONObject()
                            .put("role", "user")
                            .put("content", message)
                    )

                    conversationHistory.add(
                        JSONObject()
                            .put("role", "assistant")
                            .put("content", reply)
                    )
                }

                runOnUiThread {
                    addChatBubble("Ms.Update", reply, false)
                    saveCurrentChat()
                    welcomeText.text = "Ready"
                    onComplete(reply)
                }

            } catch (_: Exception) {
                runOnUiThread {
                    val errorReply =
                        "Sorry, I am having a connection problem. Please try again."

                    addChatBubble("Ms.Update", errorReply, false)
                    welcomeText.text = "Connection problem. Please try again."
                    onComplete(errorReply)
                }

            } finally {
                connection?.disconnect()
            }
        }
    }
}



    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (
            requestCode == AUDIO_REQUEST_CODE ||
            requestCode == VOICE_NOTE_REQUEST_CODE
        ) {
            if (
                grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            ) {
                if (requestCode == AUDIO_REQUEST_CODE) {
                    startVoiceSession()
                } else {
                    showMessage(
                        "Microphone permission granted. Now press and hold the voice-note button to record."
                    )
                }
            } else {
                showMessage("Microphone permission was denied.")
            }
        }
    }

    private fun showMessage(message: String) {
        Toast.makeText(
            this,
            message,
            Toast.LENGTH_LONG
        ).show()
    }

    override fun onStop() {
        if (voiceNoteRecording) {
            finishVoiceNoteRecording(false)
        }

        stopVoiceSession()
        super.onStop()
    }

    override fun onDestroy() {
        if (voiceNoteRecording) {
            finishVoiceNoteRecording(false)
        }

        stopVoiceSession()
        textToSpeech?.shutdown()

        
        executor.shutdown()
        voiceAsrExecutor.shutdownNow()

        super.onDestroy()
    }

private fun dp(value: Int): Int {
    return (value * resources.displayMetrics.density).toInt()
}

private fun roundedBackground(
    color: Int,
    radius: Float
): GradientDrawable {
    return GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }
}

private fun addChatBubble(
    sender: String,
    message: String,
    isUser: Boolean
) {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = if (isUser) Gravity.END else Gravity.START
        setPadding(dp(4), dp(4), dp(4), dp(4))
    }

    val bubble = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = roundedBackground(
            if (isUser) Color.rgb(220, 240, 255)
            else Color.rgb(240, 240, 240),
            dp(14).toFloat()
        )
    }

    val name = TextView(this).apply {
        text = sender
        textSize = 12f
        setTextColor(Color.DKGRAY)
    }

    val body = TextView(this).apply {
        text = message
        textSize = 16f
        setTextColor(Color.BLACK)
    }

    bubble.addView(name)
    bubble.addView(body)

    row.addView(
        bubble,
        LinearLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.78f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    )

    chatMessagesLayout.addView(row)

    chatScrollView.post {
        chatScrollView.fullScroll(View.FOCUS_DOWN)
    }
}


private fun openAttachmentPicker() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(
            Intent.EXTRA_MIME_TYPES,
            arrayOf(
                "image/jpeg",
                "image/png",
                "image/webp",
                "application/pdf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "text/plain",
                "text/markdown"
            )
        )
    }

    startActivityForResult(
        intent,
        ATTACHMENT_PICKER_REQUEST_CODE
    )
}

private fun sendAttachmentToAI(uri: Uri) {
    val user = auth.currentUser

    if (user == null) {
        showMessage("Please log in again.")
        return
    }

    // Get the selected file's name.
    var fileName = "attachment"

    try {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(
                    OpenableColumns.DISPLAY_NAME
                )
                if (index >= 0) {
                    fileName = cursor.getString(index) ?: "attachment"
                }
            }
        }
    } catch (_: Exception) {}

    val mimeType = contentResolver.getType(uri)
        ?: "application/octet-stream"

    val instruction = messageInput.text.toString().trim()
    messageInput.text.clear()

    val responseLanguage = when (selectedVoiceLanguage) {
        "lug" -> "Luganda"
        "xog" -> "Lusoga"
        else -> "English"
    }

    val languageInstruction =
        "Reply in $responseLanguage. Keep your response in this language unless the user requests another language."

    val attachmentMessage =
        "$languageInstruction\n\nUser instruction:\n$instruction"

    welcomeText.text = "Uploading and reading $fileName. Please wait..."

    user.getIdToken(false).addOnCompleteListener { tokenTask ->

        if (!tokenTask.isSuccessful) {
            showMessage("Could not verify your login.")
            welcomeText.text = "Authentication problem."
            return@addOnCompleteListener
        }

        val idToken = tokenTask.result?.token

        if (idToken.isNullOrBlank()) {
            showMessage("Your login token is unavailable.")
            welcomeText.text = "Authentication problem."
            return@addOnCompleteListener
        }

        val historyJson = JSONArray()

        synchronized(conversationHistory) {
            conversationHistory.takeLast(20).forEach {
                historyJson.put(JSONObject(it.toString()))
            }
        }

        executor.execute {
            var connection: HttpURLConnection? = null

            try {
                val boundary = "MrUpdateBoundary${UUID.randomUUID()}"

                connection = URL(
                    "https://mr-update-assistant-ai.onrender.com/chat/attachment"
                ).openConnection() as HttpURLConnection

                connection.requestMethod = "POST"
                connection.connectTimeout = 30000
                connection.readTimeout = 120000
                connection.doOutput = true
                connection.setChunkedStreamingMode(0)

                connection.setRequestProperty(
                    "Authorization",
                    "Bearer $idToken"
                )

                connection.setRequestProperty(
                    "Content-Type",
                    "multipart/form-data; boundary=$boundary"
                )

                connection.outputStream.use { output ->

                    fun writeField(name: String, value: String) {
                        output.write(
                            "--$boundary\r\n".toByteArray(Charsets.UTF_8)
                        )
                        output.write(
                            "Content-Disposition: form-data; name=\"$name\"\r\n\r\n"
                                .toByteArray(Charsets.UTF_8)
                        )
                        output.write(value.toByteArray(Charsets.UTF_8))
                        output.write("\r\n".toByteArray(Charsets.UTF_8))
                    }

                    writeField("message", attachmentMessage)
                    writeField("history", historyJson.toString())

                    val safeFileName = fileName
                        .replace("\"", "_")
                        .replace("\r", "_")
                        .replace("\n", "_")

                    output.write(
                        "--$boundary\r\n".toByteArray(Charsets.UTF_8)
                    )

                    output.write(
                        "Content-Disposition: form-data; name=\"file\"; filename=\"$safeFileName\"\r\n"
                            .toByteArray(Charsets.UTF_8)
                    )

                    output.write(
                        "Content-Type: $mimeType\r\n\r\n"
                            .toByteArray(Charsets.UTF_8)
                    )

                    val input = contentResolver.openInputStream(uri)
                        ?: throw IOException("Could not open the selected file.")

                    input.use { fileInput ->
                        fileInput.copyTo(output)
                    }

                    output.write("\r\n".toByteArray(Charsets.UTF_8))
                    output.write(
                        "--$boundary--\r\n".toByteArray(Charsets.UTF_8)
                    )
                    output.flush()
                }

                val responseCode = connection.responseCode

                val responseStream = if (responseCode in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }

                val responseText = responseStream?.bufferedReader()?.use {
                    it.readText()
                } ?: ""

                if (responseCode !in 200..299) {
                    val detail = try {
                        JSONObject(responseText).optString(
                            "detail",
                            responseText
                        )
                    } catch (_: Exception) {
                        responseText
                    }

                    throw Exception(
                        detail.ifBlank {
                            "Upload failed. Server response: $responseCode"
                        }
                    )
                }

                val result = JSONObject(responseText)

                val reply = result.optString(
                    "reply",
                    "I received your attachment, but no response was returned."
                )

                val displayedName = result.optString(
                    "filename",
                    fileName
                )

                val userMessage = if (instruction.isBlank()) {
                    "Uploaded attachment: $displayedName"
                } else {
                    "Uploaded attachment: $displayedName\n$instruction"
                }

                synchronized(conversationHistory) {
                    conversationHistory.add(
                        JSONObject()
                            .put("role", "user")
                            .put("content", userMessage)
                    )

                    conversationHistory.add(
                        JSONObject()
                            .put("role", "assistant")
                            .put("content", reply)
                    )
                }

                mainHandler.post {
                    addChatBubble("You", "📎 $userMessage", true)
                    addChatBubble("Ms.Update", reply, false)

                    saveCurrentChat()
                    welcomeText.text = "Ready"
                }

            } catch (e: Exception) {
                mainHandler.post {
                    welcomeText.text = "Attachment upload failed."
                    showMessage(
                        e.localizedMessage ?: "Could not upload the attachment."
                    )
                }
            } finally {
                connection?.disconnect()
            }
        }
    }
}


override fun onActivityResult(
    requestCode: Int,
    resultCode: Int,
    data: Intent?
) {
    super.onActivityResult(requestCode, resultCode, data)

    if (requestCode == 7001) {
        val uri = data?.data ?: return
        val bitmap = imageToSave ?: return
        try {
            contentResolver.openOutputStream(uri)?.use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it)
            } ?: throw IllegalStateException()
            showMessage("Picture saved.")
        } catch (e: Exception) {
            showMessage("Could not save the picture.")
        }
        return
    }

    if (
        requestCode == ATTACHMENT_PICKER_REQUEST_CODE &&
        resultCode == Activity.RESULT_OK
    ) {
        val uri = data?.data ?: return
        sendAttachmentToAI(uri)
        return
    }
}
override fun onBackPressed() {
    if (::studioWebView.isInitialized &&
        studioWebView.visibility == View.VISIBLE
    ) {
        studioWebView.evaluateJavascript(
            "window.showStudioChat()",
            null
        )
    } else {
        super.onBackPressed()
    }
}
}
