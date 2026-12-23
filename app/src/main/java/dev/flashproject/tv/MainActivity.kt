package dev.flashproject.tv

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

/** A warm, simple pairing flow and a small home screen for talking to Flash from the TV. */
class MainActivity : Activity() {
    private lateinit var link: FlashLink
    private lateinit var pageHost: FrameLayout
    private var currentPage = Page.HOME
    private var pendingAddress = ""
    private var pendingMode: String? = null
    private var pendingDebugEnable = false
    private var askedMic = false
    private var askedOverlay = false
    private val displayPrefs by lazy { getSharedPreferences("tv-display", MODE_PRIVATE) }
    private var scenes = emptyList<FlashScene>()
    private var desktopScene = ""
    private var holding = false
    private var noteView: TextView? = null
    private var lastNote = ""
    private var cursor = 0
    private var generation = 0
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private fun refreshDisplay(loadScenes: Boolean) {
        val token = generation
        val enabled = displayPrefs.getBoolean("notifications", false)
        val since = cursor
        thread(name = "flash-display") {
            val catalogue = if (loadScenes) runCatching {
                val reply = link.command("backgrounds")
                val items = reply.getJSONArray("scenes")
                reply.optString("current") to (0 until items.length()).mapNotNull {
                    runCatching { FlashScene.decode(items.getJSONObject(it)) }.getOrNull()
                }
            }.getOrNull() else null
            val notes = if (enabled) runCatching { link.command("notifications", since.toString()) }.getOrNull() else null
            runOnUiThread {
                if (token != generation || isFinishing || isDestroyed) return@runOnUiThread
                if (catalogue != null) {
                    desktopScene = catalogue.first
                    scenes = catalogue.second
                    applyScene()
                    if (currentPage == Page.SETTINGS && settingsSection == 3) showSettings()
                }
                if (notes != null && displayPrefs.getBoolean("notifications", false)) {
                    cursor = notes.optInt("last")
                    val items = notes.optJSONArray("notes")
                    // Flash's own notifications, questions waiting and calls; not its replies, which are a chat's
                    // title and its answer, so the last thing asked and answered would stay on the home screen
                    val item = if (items == null) null else (items.length() - 1 downTo 0)
                        .mapNotNull { items.optJSONObject(it) }.firstOrNull { it.optString("kind") != "reply" }
                    if (item != null) {
                        lastNote = listOf(item.optString("title"), item.optString("text")).filter { it.isNotBlank() }.joinToString("\n")
                        lastNote = Shown.text(lastNote)
                        noteView?.text = lastNote
                    }
                }
                if (enabled && displayPrefs.getBoolean("notifications", false))
                    handler.postDelayed({ if (token == generation) refreshDisplay(false) }, 5000)
            }
        }
    }

    private fun applyScene() {
        val choice = displayPrefs.getString("scene", "follow")
        val id = if (choice == "follow") desktopScene else choice
        val scene = scenes.find { it.id == id }
        pageHost.background = when {
            id == "ember" || !link.paired || scenes.isEmpty() -> EmberBackground()
            scene == null -> android.graphics.drawable.ColorDrawable(Color.rgb(38, 38, 36))
            else -> TVWallpaper(scene.bitmap)
        }
    }

    private fun releaseHold() {
        if (!holding) return
        holding = false
        ListenService.release()
        talkButton?.text = "Hold to talk"
    }

    private var talkActive = false
    private var homeMessage: TextView? = null
    private var talkButton: Button? = null

    private enum class Page { WELCOME, CODE, HOME, SETTINGS, CHAT }

    private val talkReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ListenService.ACTION_READY) {
                if (this@MainActivity.intent.getBooleanExtra(EXTRA_AUTO, false)) finish()
                return
            }
            if (intent?.action != ListenService.ACTION_UI) return
            talkActive = intent.getBooleanExtra(ListenService.EXTRA_UI_ACTIVE, false)
            homeMessage?.text = intent.getStringExtra(ListenService.EXTRA_UI_MESSAGE).orEmpty()
            talkButton?.text = if (holding) "Release to send" else "Hold to talk"
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        link = FlashLink(this)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        setContentView(createShell())
        if (link.paired) showHome() else showWelcome()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SHOW_HOME, false) || intent.getBooleanExtra(EXTRA_AUTO, false)) {
            if (link.paired) showHome() else showWelcome()
            if (window.decorView.hasWindowFocus()) startAfterBoot()
        }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        if (link.paired && ::pageHost.isInitialized) refreshDisplay(true)
        if (::pageHost.isInitialized && currentPage == Page.CHAT) showChat()
        val filter = IntentFilter(ListenService.ACTION_UI).apply {
            addAction(ListenService.ACTION_READY)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(talkReceiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(talkReceiver, filter)
    }

    override fun onStop() {
        visible = false
        generation++
        handler.removeCallbacksAndMessages(null)
        releaseHold()
        try { unregisterReceiver(talkReceiver) } catch (_: Exception) {}
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // The system chooser may have been accepted, cancelled or changed outside Flash.
        if (currentPage == Page.SETTINGS && settingsSection == 4) showSettings()
        if (pendingMode == FlashLink.TALK_MODE_BOTH && hasMic()) finishModeChange(FlashLink.TALK_MODE_BOTH)
        if (!intent.getBooleanExtra(EXTRA_AUTO, false) &&
            currentPage == Page.HOME && link.talkMode == FlashLink.TALK_MODE_BOTH && hasMic()) {
            ListenService.start(this)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) startAfterBoot()
    }

    private fun startAfterBoot() {
        // A boot launch needs a visible window before asking for the microphone.
        if (intent.getBooleanExtra(EXTRA_AUTO, false) && link.paired &&
            link.talkMode == FlashLink.TALK_MODE_BOTH && hasMic()) {
            try { ListenService.start(this) }
            catch (e: RuntimeException) {
                android.util.Log.w(ListenService.TAG, "could not start listening while visible", e)
                homeMessage?.text = "Couldn't start listening. Open Flash again."
            }
        }
    }

    @Deprecated("Deprecated in Android, retained for TV remotes")
    override fun onBackPressed() {
        when (currentPage) {
            Page.SETTINGS -> showHome()
            Page.CHAT -> showHome()
            Page.CODE -> showWelcome()
            Page.WELCOME -> super.onBackPressed()
            Page.HOME -> super.onBackPressed()
        }
    }

    private fun createShell(): View {
        pageHost = FrameLayout(this)
        pageHost.background = EmberBackground()
        return pageHost
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun canOverlay() = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)

    private var displayedSettingsSection = -1

    private fun present(page: Page, body: LinearLayout, focus: View? = null) {
        val previousPage = currentPage
        val oldPanel = pageHost.findViewWithTag<View>("settings-panel")
        val oldDone = pageHost.findViewWithTag<View>("settings-done")
        val oldDoneLocation = IntArray(2)
        oldDone?.getLocationInWindow(oldDoneLocation)
        val oldPanelLocation = IntArray(2)
        oldPanel?.getLocationInWindow(oldPanelLocation)
        val direction = if (settingsSection > displayedSettingsSection) 1 else -1
        val switchTab = previousPage == Page.SETTINGS && page == Page.SETTINGS &&
            displayedSettingsSection != settingsSection && oldPanel != null
        val previousScroll = (pageHost.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        val oldPanelWidth = oldPanel?.width ?: 0
        val oldPanelHeight = oldPanel?.height ?: 0
        if (switchTab) (oldPanel?.parent as? ViewGroup)?.removeView(oldPanel)
        currentPage = page
        pageHost.removeAllViews()
        val content = if (page == Page.SETTINGS) ScrollView(this).apply {
            isFillViewport = true
            addView(body)
        } else body
        pageHost.addView(content, FrameLayout.LayoutParams(-1, -1))
        if (page != previousPage) {
            content.alpha = 0f
            content.animate().alpha(1f).setDuration(220).start()
        }
        if (page == Page.SETTINGS) {
            displayedSettingsSection = settingsSection
            val panel = body.findViewWithTag<View>("settings-panel")
            val done = body.findViewWithTag<View>("settings-done")
            content.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(view: View, l: Int, t: Int, r: Int, b: Int,
                    oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                    view.removeOnLayoutChangeListener(this)
                    if (!switchTab) {
                        (content as? ScrollView)?.scrollTo(0, previousScroll)
                        return
                    }
                    val hostLocation = IntArray(2)
                    pageHost.getLocationInWindow(hostLocation)
                    val screen = pageHost.width.toFloat()
                    val oldLeft = oldPanelLocation[0] - hostLocation[0]
                    val outgoing = oldPanel!!
                    pageHost.addView(outgoing, FrameLayout.LayoutParams(oldPanelWidth, oldPanelHeight).apply {
                        leftMargin = oldLeft
                        topMargin = oldPanelLocation[1] - hostLocation[1]
                    })
                    outgoing.isEnabled = false
                    outgoing.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    // the two sections move like cards on a carousel: the old one slides all the way off the screen's
                    // edge and the new one in from the other edge, whole, with the same gap between them throughout
                    val easing = android.view.animation.PathInterpolator(.22f, .75f, .25f, 1f)
                    val off = if (direction > 0) -(oldLeft + oldPanelWidth).toFloat() else screen - oldLeft
                    outgoing.animate().translationX(off)
                        .setDuration(SLIDE_MS).setInterpolator(easing)
                        .withEndAction { pageHost.removeView(outgoing) }.start()
                    if (panel != null) {
                        val location = IntArray(2)
                        panel.getLocationInWindow(location)
                        val left = location[0] - hostLocation[0]
                        panel.translationX = if (direction > 0) screen - left else -(left + panel.width).toFloat()
                        panel.alpha = 1f
                        panel.animate().translationX(0f).setDuration(SLIDE_MS).setInterpolator(easing).start()
                    }
                    if (done != null && oldDone != null) {
                        val location = IntArray(2)
                        done.getLocationInWindow(location)
                        done.translationY = (oldDoneLocation[1] - location[1]).toFloat()
                        done.animate().translationY(0f).setDuration(SLIDE_MS).setInterpolator(easing).start()
                    }
                }
            })
        }
        if (page == Page.HOME) {
            val settings = secondary("⚙", ::showSettings).apply {
                contentDescription = "Settings"
                tooltipText = "Settings"
                setPadding(0, 0, 0, 0)
                textSize = 25f
            }
            pageHost.addView(settings, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(20)
                marginEnd = dp(32)
            })
            val chat = secondary("Chat", ::showChat).apply {
                textSize = 16f
                setPadding(dp(20), 0, dp(20), 0)
            }
            pageHost.addView(chat, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48),
                Gravity.TOP or Gravity.END).apply {
                topMargin = dp(20)
                marginEnd = dp(32 + 48 + 12)
            })
        }
        focus?.post { focus.requestFocus() }
    }

    private fun newBody(): LinearLayout {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            val inset = maxOf(dp(32), (resources.displayMetrics.widthPixels - dp(if (currentPage == Page.SETTINGS) 600 else 490)) / 2)
            setPadding(inset, dp(22), inset, dp(22))
        }
        return body
    }

    private fun add(body: LinearLayout, view: View, bottom: Int = 0) {
        body.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(bottom)
        })
    }

    private fun label(text: String, color: Int = MUTED, size: Float = 18f) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = size
        setTextColor(color)
        setLineSpacing(dp(3).toFloat(), 1f)
    }

    private fun heading(text: String) = label(text, Color.rgb(242, 230, 211), 42f).apply {
        typeface = resources.getFont(R.font.newsreader)
        setPadding(0, 0, 0, dp(4))
    }

    private fun step(text: String) = label(text, PEACH, 15f).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = .08f
    }

    private fun shape(color: Int, stroke: Int = Color.TRANSPARENT, radius: Int = 26) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != Color.TRANSPARENT) setStroke(dp(2), stroke)
    }

    private fun primary(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        textSize = 20f
        isAllCaps = false
        isFocusable = true
        minHeight = dp(48)
        setTextColor(INK)
        background = shape(PEACH, radius = 34)
        setPadding(dp(32), dp(12), dp(32), dp(12))
        setOnFocusChangeListener { view, focused ->
            view.background = shape(if (focused) Color.rgb(255, 194, 169) else PEACH, if (focused) Color.WHITE else Color.TRANSPARENT, 34)
        }
        setOnClickListener { onClick() }
    }

    private fun secondary(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        textSize = 18f
        isAllCaps = false
        isFocusable = true
        minHeight = dp(44)
        setTextColor(Color.WHITE)
        background = shape(Color.argb(34, 255, 255, 255), radius = 30)
        setOnFocusChangeListener { view, focused ->
            view.background = shape(if (focused) Color.argb(70, 255, 255, 255) else Color.argb(34, 255, 255, 255),
                if (focused) Color.argb(180, 255, 220, 200) else Color.TRANSPARENT, 30)
        }
        setOnClickListener { onClick() }
    }

    private fun entry(hint: String, value: String = "", digits: Boolean = false) = EditText(this).apply {
        setText(value)
        gravity = Gravity.CENTER
        this.hint = hint
        textSize = 24f
        setTextColor(Color.WHITE)
        setHintTextColor(Color.argb(130, 255, 255, 255))
        inputType = if (digits) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = if (digits) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
        isSingleLine = true
        setPadding(dp(16), dp(8), dp(16), dp(8))
        background = shape(Color.argb(42, 255, 255, 255), radius = 20)
        setOnFocusChangeListener { view, focused ->
            view.background = shape(Color.argb(if (focused) 64 else 42, 255, 255, 255),
                if (focused) Color.argb(170, 255, 190, 160) else Color.TRANSPARENT, 20)
        }
        if (digits) filters = arrayOf(InputFilter.LengthFilter(6))
    }

    private fun card(title: String, copy: String, selected: Boolean, onClick: () -> Unit): View {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(dp(24), dp(18), dp(24), dp(18))
            background = shape(if (selected) Color.argb(64, 246, 170, 140) else Color.argb(26, 255, 255, 255),
                if (selected) Color.argb(180, 246, 170, 140) else Color.TRANSPARENT, 22)
            setOnFocusChangeListener { v, focused ->
                v.background = shape(
                    if (selected) Color.argb(if (focused) 90 else 64, 246, 170, 140) else Color.argb(if (focused) 60 else 26, 255, 255, 255),
                    if (focused || selected) Color.argb(180, 246, 170, 140) else Color.TRANSPARENT, 22)
            }
            setOnClickListener { onClick() }
            contentDescription = "$title. $copy${if (selected) ". Selected." else ""}"
        }
        val titleView = label(title, Color.WHITE, 21f).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        val copyView = label(copy, MUTED, 16f)
        add(view, titleView, 5)
        add(view, copyView)
        return view
    }

    private fun hideKeyboard(view: View) {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun showWelcome() {
        val body = newBody()
        val machineAddress = entry("e.g. 192.168.1.20", pendingAddress.ifBlank { link.base.removePrefix("http://").removePrefix("https://") })
        add(body, step("SETUP  ·  1 OF 2"), 16)
        add(body, heading("Bring Flash to your TV"), 12)
        add(body, label("Open Watch in Flash on your computer. Enter the address you see there.", MUTED, 20f), 34)
        add(body, label("COMPUTER ADDRESS", Color.argb(210, 255, 220, 200), 14f), 10)
        add(body, machineAddress, 22)
        val continueButton = primary("Continue") {
            hideKeyboard(machineAddress)
            val address = machineAddress.text.toString().trim()
            if (address.isBlank()) {
                machineAddress.error = "Enter the computer address to continue"
                machineAddress.requestFocus()
            } else {
                pendingAddress = address
                showCode()
            }
        }
        add(body, continueButton, 12)
        machineAddress.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_NEXT || actionId == EditorInfo.IME_ACTION_DONE) {
                continueButton.performClick(); true
            } else false
        }

        present(Page.WELCOME, body, machineAddress)
    }

    private fun showCode(error: String? = null, codeValue: String = "") {
        val body = newBody()
        val codeField = entry("Six-digit code", value = codeValue, digits = true)
        val feedback = label(error.orEmpty(), if (error == null) PEACH else Color.rgb(255, 190, 170), 17f)
        lateinit var pairButton: Button
        pairButton = primary("Pair this TV") { pair(pendingAddress, codeField.text.toString(), pairButton) }
        // The button is enabled only when the full code is present; D-pad and keyboard users get the same path.
        pairButton.isEnabled = false
        pairButton.alpha = .52f
        fun updatePairButton() {
            pairButton.isEnabled = codeField.text.length == 6
            pairButton.alpha = if (pairButton.isEnabled) 1f else .52f
        }
        codeField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updatePairButton()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        add(body, step("SETUP  ·  2 OF 2"), 16)
        add(body, heading("Enter your pairing code"), 12)
        add(body, label("Use the six digits shown in Watch on your computer.", MUTED, 20f), 24)
        updatePairButton()
        add(body, label(pendingAddress, Color.WHITE, 19f), 22)
        codeField.letterSpacing = .18f
        add(body, codeField, 6)
        if (error != null) add(body, feedback, 10)
        add(body, pairButton, 10)
        val back = secondary("Back to address") { hideKeyboard(codeField); showWelcome() }
        add(body, back)
        codeField.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE && pairButton.isEnabled) {
                hideKeyboard(codeField); pairButton.performClick(); true
            } else false
        }
        present(Page.CODE, body, codeField)
    }

    private fun pair(address: String, code: String, pairButton: Button) {
        if (code.length != 6) return
        pairButton.isEnabled = false
        pairButton.text = "Connecting…"
        thread(name = "flash-pair") {
            val error = try {
                link.pair(address, code, Build.MODEL ?: "TV")
                null
            } catch (e: Exception) { e.message ?: "Could not connect to Flash." }
            runOnUiThread {
                if (error == null) {
                    pendingMode = null
                    refreshDisplay(true)
                    showHome("Paired. Hold Talk when you’re ready.")
                    askForMicAfterPairing()
                } else {
                    pairButton.isEnabled = true
                    showCode(error, code)
                }
            }
        }
    }

    private fun askForMicAfterPairing() {
        if (hasMic() || askedMic) return
        askedMic = true
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
    }

    private fun showHome(message: String? = null) {
        val body = newBody()
        homeMessage = null
        talkButton = null

        add(body, heading("Flash"), 8)


        fun beginHold() {
            if (holding || talkActive) return
            if (!hasMic()) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
                return
            }
            holding = true
            talkButton?.text = "Release to send"
            ListenService.talk(this)
        }
        val talk = primary("Hold to talk") {
            homeMessage?.text = "Hold the remote’s center button while speaking. Release to send."
        }
        talk.setOnKeyListener { _, key, event ->
            if (key !in listOf(android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_SPACE, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)) false
            else {
                if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) beginHold()
                if (event.action == android.view.KeyEvent.ACTION_UP) releaseHold()
                true
            }
        }
        talk.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> beginHold()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> releaseHold()
            }
            true
        }
        talkButton = talk
        add(body, talk, 8)
        // or type it: the remote's keyboard, a phone's Google TV keyboard, or a USB one
        val typed = entry("Or type to Flash").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            textSize = 20f
        }
        fun sendTyped() {
            val text = typed.text.toString().trim()
            if (text.isEmpty()) { typed.requestFocus(); return }
            if (talkActive) { homeMessage?.text = "Flash is busy. Send it when it's done."; return }
            ListenService.ask(this, text)
            typed.setText("")
            homeMessage?.text = "Sent: $text"
        }
        typed.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_DONE) { sendTyped(); true } else false
        }
        val send = secondary("Send") { sendTyped() }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(typed, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(send, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(12)
            })
        }
        add(body, row, 8)
        val currentStatus = label(message ?: if (!hasMic()) "Allow microphone access to talk to Flash."
            else if (link.talkMode == FlashLink.TALK_MODE_BOTH && !canOverlay()) "Hands-free is on. Allow Flash over other apps to see it while watching."
            else if (link.talkMode == FlashLink.TALK_MODE_BOTH) "Hands-free is on. Say “Hey Flash” or use the button."
            else "Hold the center button while speaking. Release to send." , MUTED, 16f)
        homeMessage = currentStatus
        add(body, currentStatus, 28)

        noteView = null
        if (displayPrefs.getBoolean("notifications", false)) {
            noteView = label(lastNote, MUTED, 15f).apply {
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            add(body, noteView!!)
        }
        present(Page.HOME, body, talk)
        if (!intent.getBooleanExtra(EXTRA_AUTO, false) &&
            link.talkMode == FlashLink.TALK_MODE_BOTH && hasMic()) ListenService.start(this)
    }

    private fun setTalkMode(mode: String) {
        if (mode == FlashLink.TALK_MODE_BOTH && !hasMic()) {
            pendingMode = mode
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
            return
        }
        if (mode == FlashLink.TALK_MODE_BOTH && !canOverlay() && !askedOverlay) {
            askedOverlay = true
            pendingMode = mode
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                finishModeChange(mode)
            }
            return
        }
        finishModeChange(mode)
    }

    private fun finishModeChange(mode: String) {
        pendingMode = null
        link.talkMode = mode
        if (mode == FlashLink.TALK_MODE_BOTH) ListenService.start(this)
        else {
            stopService(Intent(this, ListenService::class.java))
            if (link.debug) ListenService.start(this)
        }
        showSettings()
    }

    private var settingsSection = 0
    /** Said once under TV control's slider in place of what the level allows: why the level just changed. */
    private var controlNote = ""

    private fun showSettings() {
        val section = settingsSection
        val body = newBody().apply {
            gravity = Gravity.TOP
            val inset = maxOf(dp(32), (resources.displayMetrics.widthPixels - dp(600)) / 2)
            setPadding(inset, dp(36), inset, dp(24))
            // a section sliding in or out is drawn out to the screen's edges, not cut off at the column's
            clipChildren = false
            clipToPadding = false
        }
        add(body, heading("Settings"), 16)
        val tabs = LinearLayout(this)
        val sections = listOf("Voice", "Connection", "Developer", "Display", "TV")
        sections.forEachIndexed { index, title ->
            val tab = secondary(if (index == section) "•  $title" else title) { settingsSection = index; showSettings() }
            tab.textSize = 14f
            tab.setPadding(0, 0, 0, 0)
            tabs.addView(tab, LinearLayout.LayoutParams(0, dp(46), 1f).apply { if (index > 0) marginStart = dp(10) })
        }
        add(body, tabs, 22)
        if (section == 0) {
            add(body, label("HOW YOU TALK", Color.argb(210, 255, 220, 200), 14f), 10)
            val buttonMode = card("Button only", "The microphone turns on while you hold Talk.",
                link.talkMode != FlashLink.TALK_MODE_BOTH) { setTalkMode(FlashLink.TALK_MODE_BUTTON) }
            val bothMode = card("Button + Hey Flash", "Talk with the button, or say Hey Flash from anywhere.",
                link.talkMode == FlashLink.TALK_MODE_BOTH) { setTalkMode(FlashLink.TALK_MODE_BOTH) }
            add(body, buttonMode, 10)
            add(body, bothMode, 22)

            add(body, label("AFTER FLASH ANSWERS", Color.argb(210, 255, 220, 200), 14f), 10)
            val stopMode = card("Stop listening", "A press of the remote's voice button or Talk asks one thing. Press again to ask more.",
                !link.keepListening) { link.keepListening = false; showSettings() }
            val keepMode = card("Keep listening", "After each answer Flash listens again, so you can keep talking without " +
                "pressing. Each press starts a new chat. It stops when you say nothing, or when Flash starts " +
                "something playing.",
                link.keepListening) { link.keepListening = true; showSettings() }
            add(body, stopMode, 10)
            add(body, keepMode, 22)

        } else if (section == 1) {
            add(body, label("CONNECTION", Color.argb(210, 255, 220, 200), 14f), 8)
            add(body, label(link.base.removePrefix("http://").removePrefix("https://"), Color.WHITE, 19f), 12)
            add(body, secondary("Change computer", ::confirmChangeComputer), 28)

            add(body, label("VOICE", Color.argb(210, 255, 220, 200), 14f), 8)
            add(body, label(if (hasMic()) "Microphone access is allowed." else "Microphone access is needed to talk to Flash.", MUTED, 17f), 12)
            add(body, secondary("Open microphone settings", ::openAppSettings), 24)

            add(body, label("GLOW", Color.argb(210, 255, 220, 200), 14f), 8)
            add(body, label(if (canOverlay()) "Flash can appear over other apps." else "Allow this to see Flash’s glow while watching other apps.", MUTED, 17f), 12)
            add(body, secondary("Allow glow over other apps", ::openOverlaySettings), 24)

        } else if (section == 2) {
            add(body, label("DEVELOPER TOOLS", Color.argb(210, 255, 220, 200), 14f), 8)
            add(body, label("Allow Flash on your computer to test this TV’s glow and view its status.", MUTED, 17f), 12)
            val debugSwitch = secondary(if (link.debug) "Developer tools  ·  On" else "Developer tools  ·  Off") {
                if (!link.debug && !hasMic()) {
                    pendingDebugEnable = true
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
                    return@secondary
                }
                link.debug = !link.debug
                if (link.debug || link.talkMode == FlashLink.TALK_MODE_BOTH) ListenService.start(this)
                else if (link.talkMode != FlashLink.TALK_MODE_BOTH) stopService(Intent(this, ListenService::class.java))
                showSettings()
            }
            add(body, debugSwitch, 26)
        } else if (section == 3) {
            val enabled = displayPrefs.getBoolean("notifications", false)
            add(body, secondary("Flash notifications  ·  " + if (enabled) "On" else "Off") {
                displayPrefs.edit().putBoolean("notifications", !enabled).apply()
                generation++
                lastNote = ""
                refreshDisplay(true)
                showSettings()
            }, 18)
            add(body, label("Background"), 8)
            val choices = linkedMapOf("follow" to "Use Flash’s background", "ember" to "Ember Hills")
            scenes.forEach { choices[it.id] = it.title }
            choices.forEach { (id, title) ->
                val chosen = displayPrefs.getString("scene", "follow") == id
                add(body, secondary(if (chosen) "✓  $title" else title) {
                    displayPrefs.edit().putString("scene", id).apply()
                    applyScene()
                    showSettings()
                }, 6)
            }
        }
        if (section == 4) {
            add(body, label("TV CONTROL", Color.argb(210, 255, 220, 200), 14f), 8)
            val levels = FlashLink.LEVELS
            val explain = label(controlNote.ifEmpty { controlCopy(link.controlLevel) }, MUTED, 15f)
            controlNote = ""
            // Advanced needs See the screen: Flash finds its way on the TV by seeing it after each step
            val locked = if (link.seeScreen) emptySet() else setOf(levels.indexOf(FlashLink.LEVEL_ADVANCED))
            val slider = StopSlider(this, listOf("Off", "Basic", "Advanced"),
                levels.indexOf(link.controlLevel).coerceAtLeast(0), locked,
                onLocked = { explain.text = ADVANCED_NEEDS_SCREEN }) { stop ->
                link.controlLevel = levels[stop]
                explain.text = controlCopy(levels[stop])
            }
            add(body, slider, 10)
            add(body, explain, 22)
            add(body, secondary("See the screen  ·  " + if (link.seeScreen) "On" else "Off") {
                val wasAdvanced = link.advanced
                link.seeScreen = !link.seeScreen
                if (wasAdvanced && !link.advanced) {
                    controlNote = "TV control is Basic now, since Advanced needs See the screen on. Turn it on again " +
                        "to choose Advanced."
                }
                showSettings()
            }, 12)
            add(body, label("When you talk to Flash, it sees a picture of the screen and gets what's playing, so " +
                "\"what is this?\" means this. At Advanced it sees the screen again after each step it takes. The " +
                "picture needs Flash TV controls on and Android 11 or later (Flash gets the screen's words without " +
                "it); what's playing needs notification access.", MUTED, 15f), 14)
            if (link.seeScreen && !NowPlaying.allowed(this)) add(body, secondary("Let Flash see what's playing") {
                openNotificationAccess()
            }, 12)
            val assistant = AssistantSwitch.selection(this)
            add(body, secondary("Voice assistant  ·  " + assistant.title) {
                try {
                    AssistantSwitch.choose(this)
                } catch (error: Exception) {
                    android.app.AlertDialog.Builder(this).setTitle("Could not switch assistant")
                        .setMessage(error.message).setPositiveButton("OK", null).show()
                }
            }, 12)
            add(body, label(assistant.explanation, MUTED, 15f), 14)
            if (!AssistantSwitch.controlsOn(this)) add(body, secondary("Enable Flash TV controls in Android") {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }, 12)
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "settings-panel"
        }
        // Keep the title and tabs fixed while the section moves as one surface.
        while (body.childCount > 2) {
            val child = body.getChildAt(2)
            val params = child.layoutParams
            body.removeView(child)
            panel.addView(child, params)
        }
        add(body, panel)
        val done = primary("Done") { showHome() }.apply { tag = "settings-done" }
        add(body, done)
        present(Page.SETTINGS, body, tabs.getChildAt(section))
    }

    /** What TV control at LEVEL lets Flash do, for under the slider. */
    private fun controlCopy(level: String): String {
        val what = when (level) {
            FlashLink.LEVEL_BASIC -> "Flash can turn the volume up or down, mute, play or pause, go Home or Back, " +
                "open notifications and put the TV to sleep."
            FlashLink.LEVEL_ADVANCED -> "Everything in Basic, and Flash can use the TV for you: move around, open " +
                "apps, search in them, select things and skip through what's playing. It sees the screen after each " +
                "step to find its way. It never buys, rents or erases anything, and never types a password."
            else -> "Flash can't press anything on this TV. It still answers you, and sees the screen if See the " +
                "screen is on."
        }
        val needs = level != FlashLink.LEVEL_OFF && !AssistantSwitch.controlsOn(this)
        val copy = if (needs) "$what It needs Flash TV controls on in Android (below)." else what
        return if (link.seeScreen) copy else "$copy Advanced needs See the screen on (below)."
    }

    // ---------------------------------------------------------------- the chat, as bubbles

    private var chatPoll = 0
    private var chatDrawn = ""

    /** This TV's chat with Flash: what was said and answered, as bubbles, kept up to date while it is open. */
    private fun showChat() {
        val body = newBody().apply {
            gravity = Gravity.TOP
            val inset = maxOf(dp(32), (resources.displayMetrics.widthPixels - dp(760)) / 2)
            setPadding(inset, dp(30), inset, dp(24))
        }
        add(body, heading("Chat"), 10)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isFocusable = true   // the remote's up and down scroll it
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        body.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            bottomMargin = dp(16)
        })
        val done = primary("Done") { showHome() }
        add(body, done)
        present(Page.CHAT, body, done)
        chatDrawn = ""
        list.addView(label("Loading…", MUTED, 16f))
        pollChat(++chatPoll, list, scroll)
    }

    private fun pollChat(token: Int, list: LinearLayout, scroll: ScrollView) {
        val chat = link.chat
        thread(name = "flash-chat") {
            val seen = if (chat.isEmpty()) null else runCatching { link.history(chat) }.getOrNull()
            runOnUiThread {
                if (token != chatPoll || currentPage != Page.CHAT || isFinishing || isDestroyed) return@runOnUiThread
                drawChat(list, scroll, chat.isEmpty(), seen)
                handler.postDelayed({ if (token == chatPoll && currentPage == Page.CHAT) pollChat(token, list, scroll) }, 2000)
            }
        }
    }

    private fun drawChat(list: LinearLayout, scroll: ScrollView, none: Boolean, seen: FlashLink.History?) {
        val key = when {
            none -> "none"
            seen == null -> "unreachable"
            else -> "${seen.said.size}|${seen.said.lastOrNull()?.second?.length}|${seen.busy}|${seen.partial.length}"
        }
        if (key == chatDrawn) return
        val first = chatDrawn.isEmpty()
        val atEnd = !scroll.canScrollVertically(1)
        chatDrawn = key
        list.removeAllViews()
        when {
            none || (seen != null && seen.said.isEmpty() && !seen.busy) ->
                list.addView(label("Nothing said yet. What you ask Flash on this TV shows here.", MUTED, 17f))
            seen == null -> list.addView(label("Flash on the computer didn't answer. Is it running?", MUTED, 17f))
            else -> {
                for ((mine, text) in seen.said) list.addView(bubble(plain(text), mine))
                if (seen.busy) list.addView(bubble(plain(seen.partial).ifEmpty { "…" }, false))
            }
        }
        // new words come in at the bottom; stay there unless the remote scrolled up to read
        if (first || atEnd) scroll.post { scroll.scrollTo(0, list.height) }
    }

    /** Flash's words as plain text for a bubble: no voice directions, no marks of bold or headings. */
    private fun plain(text: String) = Shown.text(text).replace("**", "").replace("__", "").replace("`", "")
        .replace(Regex("(?m)^#{1,6}\\s*"), "").trim()

    /** One thing said, in a bubble: the user's on the right in Flash's peach, Flash's on the left. */
    private fun bubble(text: String, mine: Boolean): View {
        val r = dp(22).toFloat()
        val tail = dp(6).toFloat()
        val words = TextView(this).apply {
            this.text = text
            textSize = 18f
            setTextColor(if (mine) INK else Color.WHITE)
            setLineSpacing(dp(3).toFloat(), 1f)
            maxWidth = dp(520)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply {
                setColor(if (mine) PEACH else Color.argb(46, 255, 255, 255))
                // the corner nearest the speaker's side stays small, like a speech bubble's tail
                cornerRadii = if (mine) floatArrayOf(r, r, r, r, tail, tail, r, r)
                    else floatArrayOf(r, r, r, r, r, r, tail, tail)
            }
        }
        return LinearLayout(this).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            setPadding(0, 0, 0, dp(10))
            addView(words, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /** Change computer signs this TV out of Flash, so it asks first. */
    private fun confirmChangeComputer() {
        val from = link.base.removePrefix("http://").removePrefix("https://")
        confirm("Change computer?",
            "This TV signs out of Flash on $from. TV control goes back to Off, and you pair with a computer again. " +
                "Your Android default assistant stays as selected.",
            "Change computer", ::changeComputer)
    }

    /** A question over the page, made for the remote: Cancel and ACTION side by side, with Cancel selected first so
     *  a stray OK changes nothing. Back is Cancel too. */
    private fun confirm(title: String, message: String, action: String, onConfirm: () -> Unit) {
        val dialog = Dialog(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(40), dp(32), dp(40), dp(32))
            background = shape(Color.rgb(46, 26, 20), Color.argb(110, 246, 170, 140), 28)
        }
        add(box, heading(title).apply { textSize = 32f }, 12)
        add(box, label(message, MUTED, 17f), 28)
        val cancel = secondary("Cancel") { dialog.dismiss() }
        val go = primary(action) {
            dialog.dismiss()
            onConfirm()
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(cancel, LinearLayout.LayoutParams(0, dp(56), 1f).apply { marginEnd = dp(8) })
        row.addView(go, LinearLayout.LayoutParams(0, dp(56), 1f).apply { marginStart = dp(8) })
        add(box, row)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(box)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(minOf(dp(600), resources.displayMetrics.widthPixels - dp(64)),
            ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.setOnShowListener { cancel.requestFocus() }
        dialog.show()
    }

    private fun changeComputer() {
        generation++
        cursor = 0
        lastNote = ""
        scenes = emptyList()
        desktopScene = ""
        pageHost.background = EmberBackground()
        stopService(Intent(this, ListenService::class.java))
        link.key = ""
        link.chat = ""
        link.controlLevel = FlashLink.LEVEL_OFF
        link.debug = false
        link.talkMode = FlashLink.TALK_MODE_BUTTON
        pendingMode = null
        pendingAddress = link.base.removePrefix("http://").removePrefix("https://")
        showWelcome()
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    /** Notification access, so Flash can see what is playing: Android's page for it, or how to give it from a
     *  computer on a TV that has none. */
    private fun openNotificationAccess() {
        val pages = ArrayList<Intent>()
        if (Build.VERSION.SDK_INT >= 30) pages.add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, NowPlaying.component(this).flattenToString()))
        pages.add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        for (page in pages) {
            try { startActivity(page); return } catch (_: Exception) {}
        }
        android.app.AlertDialog.Builder(this).setTitle("Give it from a computer")
            .setMessage("This TV has no page for notification access. With adb connected, run:\n\nadb shell cmd notification " +
                "allow_listener dev.flashproject.tv/dev.flashproject.tv.NowPlayingListener")
            .setPositiveButton("OK", null).show()
    }

    private fun openOverlaySettings() {
        if (Build.VERSION.SDK_INT >= 23) {
            try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
            catch (_: Exception) { openAppSettings() }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MIC) return
        if (pendingDebugEnable) {
            pendingDebugEnable = false
            if (hasMic()) {
                link.debug = true
                ListenService.start(this)
                showSettings()
            } else showSettings()
            return
        }
        val mode = pendingMode
        if (!hasMic()) {
            pendingMode = null
            showHome("Microphone access is off. Turn it on in Settings to talk to Flash.")
            return
        }
        if (mode != null) finishModeChange(mode)
        else if (link.talkMode == FlashLink.TALK_MODE_BOTH) ListenService.start(this)
        else showHome("Microphone ready. Hold Talk whenever you want Flash.")
    }

    companion object {
        /** Whether Flash's own screen is showing, so a talk started there needs no glow. */
        @Volatile var visible = false
        const val EXTRA_AUTO = "auto"
        const val EXTRA_SHOW_HOME = "show_home"
        private const val REQUEST_MIC = 1
        /** How long a Settings section takes to slide across the screen. */
        private const val SLIDE_MS = 420L
        private const val ADVANCED_NEEDS_SCREEN = "Advanced needs See the screen on (below): Flash finds its way on " +
            "the TV by seeing the screen after each step. Turn on See the screen, then choose Advanced."
        private val INK = Color.rgb(40, 20, 14)
        private val PEACH = Color.rgb(246, 170, 140)
        private val MUTED = Color.argb(205, 255, 255, 255)
    }
}
