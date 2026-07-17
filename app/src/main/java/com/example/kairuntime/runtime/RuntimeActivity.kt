package com.example.kairuntime.runtime

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.kairuntime.KaiRuntimeApplication
import com.example.kairuntime.R
import com.example.kairuntime.database.AppDatabase
import com.example.kairuntime.database.InstalledKaiApp
import com.example.kairuntime.compat.LegacyViewportDetector
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.io.File
import kotlin.math.max
import kotlin.math.min

class RuntimeActivity : Activity() {
    private lateinit var app: InstalledKaiApp
    private lateinit var server: AppHttpServer
    private lateinit var runtime: GeckoRuntime
    private lateinit var session: GeckoSession
    private var geckoView: GeckoView? = null
    private lateinit var console: TextView
    private val ports = linkedSetOf<WebExtension.Port>()
    private val trustedPorts = linkedSetOf<WebExtension.Port>()
    private val mediaActivePorts = linkedSetOf<WebExtension.Port>()
    private val externalPermissionDecisions = mutableMapOf<String, MutableMap<String, Boolean>>()
    private var runtimeExtension: WebExtension? = null
    private var runtimeBridgeConfig = JSONObject()
    private var pendingLocationCallback: PendingApiCallback? = null
    private var pendingNotification: PendingNotification? = null
    private var pendingGeckoPermission: GeckoSession.PermissionDelegate.Callback? = null
    private var pendingFilePrompt: GeckoSession.PromptDelegate.FilePrompt? = null
    private var pendingFileResult: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? = null
    private var activeLocationManager: LocationManager? = null
    private var activeLocationListener: LocationListener? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockReferences = 0
    private var screenWakeLockReferences = 0
    private var canGoBack = false
    private val handler = Handler(Looper.getMainLooper())
    private val consoleLines = ArrayDeque<String>()
    private lateinit var toolbarView: LinearLayout
    private lateinit var appSurface: FrameLayout
    private lateinit var keypadContainer: LinearLayout
    private lateinit var consoleContainer: ScrollView
    private lateinit var toggleKeysButton: Button
    private lateinit var toggleLogButton: Button
    private var controlsDock: LinearLayout? = null
    private var keypadRegionHeight = 0
    private var keypadVisible = false
    private var consoleVisible = false
    private var toolbarVisible = true
    private var safeTop = 0
    private var safeBottom = 0
    private var safeLeft = 0
    private var safeRight = 0
    private var layoutPending = false
    private var legacyViewport = false
    private var legacyViewportWidth = LEGACY_PORTRAIT_WIDTH
    private var legacyViewportHeight = LEGACY_PORTRAIT_HEIGHT
    private var keypadPreferred = false
    private val hideToolbarRunnable = Runnable { setToolbarVisible(false) }
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        val state = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> "gain"
            AudioManager.AUDIOFOCUS_LOSS -> "loss"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "loss-transient"
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "duck"
            else -> "unknown"
        }
        handler.post { broadcastAudioFocus(state) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appId = intent.getStringExtra(EXTRA_APP_ID)
        val installed = appId?.let { AppDatabase(this).use { db -> db.get(it) } }
        if (installed == null) {
            Toast.makeText(this, "Application is no longer installed", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        app = installed
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        volumeControlStream = AudioManager.STREAM_MUSIC
        val manifest = runCatching { JSONObject(File(app.manifestPath).readText(Charsets.UTF_8)) }.getOrDefault(JSONObject())
        applyManifestOrientation(manifest.optString("orientation"))
        try {
            val runtimeScript = assets.open("extensions/kai-runtime/page-runtime.js").use { it.readBytes() }
            val runtimeConfig = manifest.optJSONObject("kai_runtime")?.let { JSONObject(it.toString()) } ?: JSONObject()
            val permissions = manifest.optJSONObject("permissions") ?: JSONObject()
            var systemXhrEnabled = false
            val permissionKeys = permissions.keys()
            while (permissionKeys.hasNext()) {
                if (permissionKeys.next().equals("systemXHR", ignoreCase = true)) {
                    systemXhrEnabled = true
                    break
                }
            }
            runtimeConfig.put("system_xhr", systemXhrEnabled)
            legacyViewport = runtimeConfig.optString("viewport_profile", "adaptive")
                .equals("legacy", ignoreCase = true)
            if (legacyViewport) {
                val configuredWidth = runtimeConfig.optInt("viewport_width")
                val configuredHeight = runtimeConfig.optInt("viewport_height")
                val viewport = if (configuredWidth >= 120 && configuredHeight >= 120) {
                    LegacyViewportDetector.Spec(configuredWidth, configuredHeight, "manifest-config")
                } else {
                    LegacyViewportDetector.detect(File(app.installationPath), manifest.optString("orientation"))
                }
                legacyViewportWidth = viewport.width
                legacyViewportHeight = viewport.height
                runtimeConfig.put("viewport_width", viewport.width)
                runtimeConfig.put("viewport_height", viewport.height)
                runtimeConfig.put("viewport_orientation", if (viewport.isLandscape) "landscape" else "portrait")
                if (!runtimeConfig.has("viewport_detection")) runtimeConfig.put("viewport_detection", viewport.source)
            }
            val inputProfile = runtimeConfig.optString("input_profile")
            keypadPreferred = when {
                inputProfile.equals("keypad", ignoreCase = true) -> true
                inputProfile.isNotBlank() -> false
                legacyViewport -> detectInstalledKeypadUsage()
                else -> false
            }
            keypadVisible = keypadPreferred
            runtimeBridgeConfig = JSONObject(runtimeConfig.toString())
            server = AppHttpServer(File(app.installationPath), app.port, runtimeScript, runtimeConfig.toString())
        } catch (error: Exception) {
            Toast.makeText(this, "Could not start app server: ${error.message}", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val appView = GeckoView(this)
        geckoView = appView
        setContentView(createContent(appView))
        applyImmersiveFullscreen()
        runtime = (application as KaiRuntimeApplication).geckoRuntime
        session = GeckoSession(
            GeckoSessionSettings.Builder()
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .userAgentOverride(KAIOS_USER_AGENT)
                .displayMode(GeckoSessionSettings.DISPLAY_MODE_STANDALONE)
                .build(),
        )
        session.permissionDelegate = permissionDelegate
        session.navigationDelegate = navigationDelegate
        session.contentDelegate = contentDelegate
        session.promptDelegate = promptDelegate
        session.open(runtime)
        appView.setSession(session)
        installRuntimeExtension()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            if (canGoBack) session.goBack() else finish()
            return true
        }
        val key = hardwareKey(event.keyCode) ?: return super.dispatchKeyEvent(event)
        sendKey(key, if (event.action == KeyEvent.ACTION_DOWN) "down" else "up", event.repeatCount > 0)
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_LOCATION -> pendingLocationCallback?.also {
                pendingLocationCallback = null
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) requestLocation(it)
                else respond(it.port, it.callbackId, false, error = "Android location permission denied")
            }
            REQUEST_NOTIFICATIONS -> pendingNotification?.also {
                pendingNotification = null
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) showNotification(it)
                else respond(it.port, it.callbackId, false, error = "Android notification permission denied")
            }
            REQUEST_GECKO_PERMISSION -> pendingGeckoPermission?.also {
                pendingGeckoPermission = null
                if (grantResults.isNotEmpty() && grantResults.all { result -> result == PackageManager.PERMISSION_GRANTED }) it.grant()
                else it.reject()
            }
        }
    }


    @Deprecated("Deprecated in Android; kept for GeckoView file picker compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_FILE_PICKER) return
        val prompt = pendingFilePrompt
        val result = pendingFileResult
        pendingFilePrompt = null
        pendingFileResult = null
        if (prompt == null || result == null) return

        val uris = mutableListOf<Uri>()
        data?.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) uris += clip.getItemAt(index).uri
        }
        data?.data?.let { if (it !in uris) uris += it }
        val response = when {
            resultCode != RESULT_OK || uris.isEmpty() -> prompt.dismiss()
            uris.size == 1 -> prompt.confirm(applicationContext, uris.first())
            else -> prompt.confirm(applicationContext, uris.toTypedArray())
        }
        result.complete(response)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::session.isInitialized) {
            runtimeExtension?.let { extension ->
                runCatching { session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP) }
            }
            session.permissionDelegate = null
            session.navigationDelegate = null
            session.contentDelegate = null
            session.promptDelegate = null
        }
        ports.toList().forEach { port -> runCatching { port.disconnect() } }
        ports.clear()
        trustedPorts.clear()
        mediaActivePorts.clear()
        abandonMediaAudioFocus()
        clearActiveLocationRequest()
        releaseAllWakeLocks()
        runtimeExtension = null
        val filePrompt = pendingFilePrompt
        val fileResult = pendingFileResult
        pendingFilePrompt = null
        pendingFileResult = null
        if (filePrompt != null && fileResult != null) runCatching { fileResult.complete(filePrompt.dismiss()) }
        pendingLocationCallback = null
        pendingNotification = null
        pendingGeckoPermission = null
        geckoView?.let { view -> runCatching { view.releaseSession() } }
        geckoView = null
        if (::session.isInitialized && session.isOpen) runCatching { session.close() }
        if (::server.isInitialized) server.close()
        super.onDestroy()
    }

    private fun detectInstalledKeypadUsage(): Boolean {
        val root = File(app.installationPath)
        var inspectedFiles = 0
        return root.walkTopDown().any { file ->
            if (!file.isFile || inspectedFiles >= MAX_KEYPAD_SCAN_FILES) return@any false
            if (file.extension.lowercase() !in KEYPAD_SCAN_EXTENSIONS || file.length() > MAX_KEYPAD_SCAN_FILE_BYTES) {
                return@any false
            }
            inspectedFiles++
            runCatching { KEYPAD_USAGE_REGEX.containsMatchIn(file.readText(Charsets.UTF_8)) }
                .getOrDefault(false)
        }
    }

    private fun createContent(geckoView: GeckoView): View {
        geckoView.setBackgroundColor(Color.BLACK)
        geckoView.isFocusable = true
        geckoView.isFocusableInTouchMode = true
        geckoView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                geckoView.requestFocus()
                if (keypadVisible && !keypadPreferred) setKeypadVisible(false)
                if (event.y <= dp(52)) showToolbarTemporarily()
                else scheduleToolbarAutoHide()
            }
            false
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = false
        }

        appSurface = FrameLayout(this).apply {
            background = rounded(Color.rgb(8, 14, 12), dp(16).toFloat())
            clipToPadding = false
            clipChildren = true
            clipToOutline = true
            addView(geckoView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
        }
        root.addView(appSurface, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        toolbarView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.argb(210, 12, 18, 16), dp(10).toFloat())
            addView(TextView(this@RuntimeActivity).apply {
                text = app.name
                setTextColor(Color.WHITE)
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(compactButton("Reload") {
                showToolbarTemporarily()
                session.reload()
            })
            addView(compactButton("Close") { finish() })
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) showToolbarTemporarily()
                false
            }
        }
        root.addView(toolbarView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(48),
            Gravity.TOP,
        ).apply {
            setMargins(dp(8), dp(8), dp(8), 0)
        })

        console = TextView(this).apply {
            setTextColor(Color.rgb(163, 224, 192))
            setBackgroundColor(Color.rgb(7, 12, 10))
            typeface = Typeface.MONOSPACE
            textSize = 10f
            setPadding(dp(8), dp(6), dp(8), dp(6))
            text = "[RUNTIME] Starting ${app.name}"
        }
        consoleContainer = ScrollView(this).apply {
            visibility = View.GONE
            background = rounded(Color.argb(228, 7, 12, 10), dp(8).toFloat())
            addView(console)
        }
        root.addView(consoleContainer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(150),
            Gravity.BOTTOM,
        ).apply {
            setMargins(dp(8), 0, dp(8), dp(58))
        })

        keypadContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (keypadVisible) View.VISIBLE else View.GONE
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = rounded(Color.argb(244, 3, 6, 5), dp(12).toFloat())
            addView(createKeypad(), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ))
        }
        // The keypad panel plus the bottom dock uses roughly 40% of the display.
        keypadRegionHeight = (resources.displayMetrics.heightPixels * 0.34f).toInt()
        root.addView(keypadContainer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            keypadRegionHeight,
            Gravity.BOTTOM,
        ).apply {
            setMargins(dp(8), 0, dp(8), dp(58))
        })

        toggleKeysButton = dockButton("KEYS") { setKeypadVisible(!keypadVisible) }
        toggleLogButton = dockButton("LOG") { setConsoleVisible(!consoleVisible) }
        controlsDock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = rounded(Color.argb(224, 24, 34, 30), dp(22).toFloat())
            addView(toggleLogButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(dp(3), 0, dp(3), 0) })
            addView(toggleKeysButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        root.addView(controlsDock, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            setMargins(dp(8), 0, dp(8), dp(8))
        })

        root.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                )
                safeTop = bars.top
                safeBottom = bars.bottom
                safeLeft = bars.left
                safeRight = bars.right
            } else {
                @Suppress("DEPRECATION")
                run {
                    safeTop = insets.systemWindowInsetTop
                    safeBottom = insets.systemWindowInsetBottom
                    safeLeft = insets.systemWindowInsetLeft
                    safeRight = insets.systemWindowInsetRight
                }
            }
            applyOverlayInsets()
            requestViewportLayout()
            insets
        }
        root.requestApplyInsets()

        requestViewportLayout()
        refreshOverlayButtons()
        if (keypadVisible) toolbarView.post { setToolbarVisible(false) }
        else scheduleToolbarAutoHide()
        return root
    }

    /** Positions the floating overlays (toolbar, console, keypad, dock) inside the safe area. */
    private fun applyOverlayInsets() {
        if (::toolbarView.isInitialized) {
            (toolbarView.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.setMargins(safeLeft + dp(8), safeTop + dp(8), safeRight + dp(8), 0)
                toolbarView.layoutParams = lp
            }
        }
        val dockGap = safeBottom + dp(8)
        val overlayBottom = safeBottom + dockBarHeight()
        if (::consoleContainer.isInitialized) {
            (consoleContainer.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.setMargins(safeLeft + dp(8), 0, safeRight + dp(8), overlayBottom)
                consoleContainer.layoutParams = lp
            }
        }
        if (::keypadContainer.isInitialized) {
            (keypadContainer.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.setMargins(safeLeft + dp(8), 0, safeRight + dp(8), overlayBottom)
                keypadContainer.layoutParams = lp
            }
        }
        controlsDock?.let { dock ->
            (dock.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.setMargins(0, 0, 0, dockGap)
                dock.layoutParams = lp
            }
        }
    }

    private fun dockBarHeight(): Int = controlsDock?.height?.takeIf { it > 0 }?.plus(dp(14)) ?: dp(56)

    /** Coalesces multiple layout requests into a single pass after the next frame. */
    private fun requestViewportLayout() {
        if (layoutPending || !::appSurface.isInitialized) return
        layoutPending = true
        appSurface.post {
            layoutPending = false
            updateAppViewportLayout()
        }
    }

    private fun updateAppViewportLayout() {
        if (!::appSurface.isInitialized) return
        val parent = appSurface.parent as? View ?: return
        val parentWidth = parent.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val parentHeight = parent.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val topInset = if (toolbarVisible) {
            toolbarView.height.takeIf { it > 0 }?.plus(safeTop + dp(16)) ?: (safeTop + dp(64))
        } else {
            safeTop + dp(12)
        }
        val baseBottom = safeBottom + dockBarHeight()
        val consoleInset = if (consoleVisible) {
            val measured = consoleContainer.height
            (if (measured > 0) measured else dp(150)) + baseBottom + dp(8)
        } else {
            0
        }
        val leftInset = safeLeft + dp(10)
        val rightInset = safeRight + dp(10)
        val availableWidth = max(1, parentWidth - leftInset - rightInset)
        val params = (appSurface.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        if (legacyViewport && keypadVisible && !consoleVisible) {
            // Treat the game and its virtual keypad as one vertical stage. Older landscape games
            // otherwise get fitted into a portrait 240x320 slot and leave a large unused gap.
            val keypadHeight = (keypadContainer.height.takeIf { it > 0 } ?: keypadRegionHeight)
                .coerceAtMost((parentHeight * 0.42f).toInt())
            val stageBottom = baseBottom + dp(8)
            val stageHeight = max(1, parentHeight - topInset - stageBottom)
            val gap = dp(10)
            val gameMaxHeight = max(1, stageHeight - keypadHeight - gap)
            val legacyRatio = legacyViewportWidth.toFloat() / legacyViewportHeight.toFloat()
            val fittedWidth = min(availableWidth, (gameMaxHeight * legacyRatio).toInt()).coerceAtLeast(1)
            val fittedHeight = min(gameMaxHeight, (fittedWidth / legacyRatio).toInt()).coerceAtLeast(1)
            val combinedHeight = fittedHeight + gap + keypadHeight
            val stageTop = topInset + max(0, (stageHeight - combinedHeight) / 2)

            params.width = fittedWidth
            params.height = fittedHeight
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            params.setMargins(leftInset, stageTop, rightInset, 0)
            appSurface.layoutParams = params

            (keypadContainer.layoutParams as? FrameLayout.LayoutParams)?.let { keypadParams ->
                keypadParams.width = availableWidth
                keypadParams.height = keypadHeight
                keypadParams.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                keypadParams.setMargins(leftInset, stageTop + fittedHeight + gap, rightInset, 0)
                keypadContainer.layoutParams = keypadParams
            }
            return
        }

        // Restore the normal bottom-anchored keypad position when it is not part of a legacy stage.
        if (::keypadContainer.isInitialized) {
            (keypadContainer.layoutParams as? FrameLayout.LayoutParams)?.let { keypadParams ->
                keypadParams.width = ViewGroup.LayoutParams.MATCH_PARENT
                keypadParams.height = keypadRegionHeight
                keypadParams.gravity = Gravity.BOTTOM
                keypadParams.setMargins(safeLeft + dp(8), 0, safeRight + dp(8), safeBottom + dockBarHeight())
                keypadContainer.layoutParams = keypadParams
            }
        }

        val keypadInset = if (keypadVisible) {
            val region = keypadContainer.height.takeIf { it > 0 } ?: keypadRegionHeight
            region + baseBottom + dp(8)
        } else {
            0
        }
        val bottomInset = max(baseBottom, max(keypadInset, consoleInset))
        val availableHeight = max(1, parentHeight - topInset - bottomInset)

        if (legacyViewport) {
            val legacyRatio = legacyViewportWidth.toFloat() / legacyViewportHeight.toFloat()
            val fittedWidth = min(availableWidth, (availableHeight * legacyRatio).toInt()).coerceAtLeast(1)
            val fittedHeight = min(availableHeight, (fittedWidth / legacyRatio).toInt()).coerceAtLeast(1)
            val verticalGap = max(0, availableHeight - fittedHeight)
            params.width = fittedWidth
            params.height = fittedHeight
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // Landscape games are width-limited on a portrait phone, so keep them close to the
            // toolbar instead of centering them in a tall black column. Portrait apps stay centered.
            val extraTop = if (legacyViewportWidth > legacyViewportHeight) dp(8) else verticalGap / 2
            params.setMargins(leftInset, topInset + extraTop, rightInset, 0)
        } else {
            params.width = ViewGroup.LayoutParams.MATCH_PARENT
            params.height = ViewGroup.LayoutParams.MATCH_PARENT
            params.gravity = Gravity.CENTER
            params.setMargins(leftInset, topInset, rightInset, bottomInset)
        }
        appSurface.layoutParams = params
    }

    private fun createKeypad(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(symbolKeyRow(), weightedKeyRow(0.62f))
        addView(keyRow(listOf(
            "L" to "SoftLeft", "↑" to "ArrowUp", "R" to "SoftRight",
            "7" to "7", "8" to "8", "9" to "9",
        )), weightedKeyRow())
        addView(keyRow(listOf(
            "←" to "ArrowLeft", "OK" to "Enter", "→" to "ArrowRight",
            "4" to "4", "5" to "5", "6" to "6",
        )), weightedKeyRow())
        addView(keyRow(listOf(
            "BACK" to "Backspace", "↓" to "ArrowDown", "END" to "EndCall",
            "1" to "1", "2" to "2", "3" to "3",
        )), weightedKeyRow())
    }

    private fun symbolKeyRow() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(View(this@RuntimeActivity), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.5f))
        addView(keyRow(listOf("*" to "*", "0" to "0", "#" to "#")), LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.MATCH_PARENT,
            3f,
        ))
        addView(View(this@RuntimeActivity), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.5f))
    }

    private fun weightedKeyRow(weight: Float = 1f) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        0,
        weight,
    )

    private fun keyRow(keys: List<Pair<String, String>>) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        keys.forEach { (label, key) ->
            val isFunctionKey = key.first().isLetter()
            val isNumberPadKey = key.length == 1
            val faceColor = if (isFunctionKey) Color.rgb(13, 19, 17) else Color.rgb(7, 11, 10)
            addView(Button(this@RuntimeActivity).apply {
                text = label
                textSize = if (isNumberPadKey) 18f else 13f
                setTextColor(if (isFunctionKey) Color.rgb(214, 236, 224) else Color.WHITE)
                isAllCaps = false
                minHeight = 0
                minimumHeight = 0
                setPadding(0, 0, 0, 0)
                background = keyFace(faceColor)
                setOnTouchListener(repeatingKeyListener(key))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
    }

    /** A pressed-state key background so touches give clear visual feedback. */
    private fun keyFace(color: Int): android.graphics.drawable.StateListDrawable {
        val normal = rounded(color, dp(14).toFloat()).apply {
            setStroke(dp(1), Color.rgb(52, 65, 59))
        }
        val pressed = rounded(ACCENT, dp(14).toFloat()).apply {
            setStroke(dp(1), Color.WHITE)
        }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun repeatingKeyListener(key: String) = View.OnTouchListener { view, event ->
        val repeat = object : Runnable {
            override fun run() {
                sendKey(key, "down", true)
                handler.postDelayed(this, KEY_REPEAT_MS)
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.isPressed = true
                sendKey(key, "down", false)
                view.setTag(R.id.key_repeat_tag, repeat)
                handler.postDelayed(repeat, KEY_LONG_PRESS_MS)
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.isPressed = false
                (view.getTag(R.id.key_repeat_tag) as? Runnable)?.let(handler::removeCallbacks)
                sendKey(key, "up", false)
                if (event.actionMasked == MotionEvent.ACTION_UP) view.performClick()
                true
            }
            else -> true
        }
    }

    private fun dockButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 10.5f
        setTextColor(Color.WHITE)
        isAllCaps = true
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(14), dp(6), dp(14), dp(6))
        background = keyFace(Color.rgb(44, 60, 54))
        setOnClickListener { action() }
    }

    private fun setToolbarVisible(visible: Boolean) {
        if (!::toolbarView.isInitialized || toolbarVisible == visible) return
        toolbarVisible = visible
        handler.removeCallbacks(hideToolbarRunnable)
        toolbarView.animate().cancel()
        if (visible) {
            toolbarView.visibility = View.VISIBLE
            toolbarView.alpha = 0f
            toolbarView.translationY = -dp(18).toFloat()
            toolbarView.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(160L)
                .start()
        } else {
            toolbarView.animate()
                .alpha(0f)
                .translationY(-toolbarView.height.toFloat())
                .setDuration(180L)
                .withEndAction {
                    toolbarView.visibility = View.GONE
                    requestViewportLayout()
                }
                .start()
        }
        requestViewportLayout()
    }

    private fun showToolbarTemporarily() {
        setToolbarVisible(true)
        scheduleToolbarAutoHide()
    }

    private fun scheduleToolbarAutoHide() {
        handler.removeCallbacks(hideToolbarRunnable)
        if (toolbarVisible && !keypadVisible && !consoleVisible) {
            handler.postDelayed(hideToolbarRunnable, TOOLBAR_AUTO_HIDE_MS)
        }
    }

    private fun setKeypadVisible(visible: Boolean) {
        keypadVisible = visible
        if (visible && consoleVisible) setConsoleVisible(false)
        if (::keypadContainer.isInitialized) keypadContainer.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) setToolbarVisible(false) else showToolbarTemporarily()
        requestViewportLayout()
        refreshOverlayButtons()
    }

    private fun setConsoleVisible(visible: Boolean) {
        consoleVisible = visible
        if (visible && keypadVisible) setKeypadVisible(false)
        if (::consoleContainer.isInitialized) consoleContainer.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) showToolbarTemporarily() else scheduleToolbarAutoHide()
        requestViewportLayout()
        refreshOverlayButtons()
    }

    private fun refreshOverlayButtons() {
        if (::toggleKeysButton.isInitialized) toggleKeysButton.text = if (keypadVisible) "APP" else "KEYS"
        if (::toggleLogButton.isInitialized) toggleLogButton.text = if (consoleVisible) "HIDE LOG" else "LOG"
    }

    private fun applyImmersiveFullscreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveFullscreen()
        if (mediaActivePorts.isNotEmpty()) requestMediaAudioFocus()
        if (::toolbarView.isInitialized) showToolbarTemporarily()
    }

    override fun onPause() {
        abandonMediaAudioFocus()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
            scheduleToolbarAutoHide()
            requestViewportLayout()
        }
    }


    private fun broadcastAudioFocus(state: String) {
        val message = JSONObject()
            .put("type", "audio-focus")
            .put("state", state)
        ports.toList().forEach { connectedPort ->
            runCatching { connectedPort.postMessage(message) }
        }
    }

    private fun requestMediaAudioFocus() {
        if (!::audioManager.isInitialized) return
        if (Build.VERSION.SDK_INT >= 26) {
            val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build())
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .setAcceptsDelayedFocusGain(true)
                .build()
                .also { audioFocusRequest = it }
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
    }

    private fun abandonMediaAudioFocus() {
        if (!::audioManager.isInitialized) return
        if (Build.VERSION.SDK_INT >= 26) {
            audioFocusRequest?.let(audioManager::abandonAudioFocusRequest)
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusChangeListener)
        }
    }

    private fun installRuntimeExtension() {
        runtime.webExtensionController.ensureBuiltIn(EXTENSION_URI, EXTENSION_ID).accept({ extension ->
            if (extension == null) {
                log("[ERROR] Runtime extension was not installed")
                return@accept
            }
            runtimeExtension = extension
            session.webExtensionController.setMessageDelegate(extension, messageDelegate, NATIVE_APP)
            val url = "http://127.0.0.1:${app.port}/${app.launchPath}"
            log("[APP] Opened /${app.launchPath}")
            session.loadUri(url)
        }, { error ->
            log("[ERROR] Runtime injection failed: ${error?.message ?: "unknown error"}")
        })
    }

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onCanGoBack(geckoSession: GeckoSession, value: Boolean) {
            canGoBack = value
        }

        override fun onNewSession(
            geckoSession: GeckoSession,
            uri: String,
        ): GeckoResult<GeckoSession>? {
            return GeckoResult.fromValue(null)
        }

        override fun onLoadRequest(
            geckoSession: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? {
            val uri = request.uri
            if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                if (request.hasUserGesture) geckoSession.loadUri(uri)
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            val scheme = runCatching { Uri.parse(uri).scheme?.lowercase() }.getOrNull()
            if (scheme != null && scheme !in setOf("http", "https", "about", "data", "blob")) {
                val handled = runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                    true
                }.getOrDefault(false)
                if (handled) return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            return null
        }
    }

    private val contentDelegate = object : GeckoSession.ContentDelegate {
        override fun onCloseRequest(geckoSession: GeckoSession) {
            finish()
        }

        override fun onFullScreen(geckoSession: GeckoSession, fullScreen: Boolean) {
            if (fullScreen) setToolbarVisible(false) else showToolbarTemporarily()
            applyImmersiveFullscreen()
            requestViewportLayout()
        }

        override fun onCrash(geckoSession: GeckoSession) {
            log("[ERROR] Gecko content process crashed")
            Toast.makeText(this@RuntimeActivity, "Web process crashed. Reloading…", Toast.LENGTH_LONG).show()
            runCatching {
                geckoSession.open(runtime)
                geckoSession.loadUri("http://127.0.0.1:${app.port}/${app.launchPath}")
            }
        }
    }

    private fun postBridgeStatus(port: WebExtension.Port) {
        val trusted = port in trustedPorts
        runCatching {
            port.postMessage(JSONObject()
                .put("type", "bridge-status")
                .put("trusted", trusted)
                .put("config", if (trusted) JSONObject(runtimeBridgeConfig.toString()) else JSONObject()))
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(connectedPort: WebExtension.Port) {
            val sender = connectedPort.sender
            val expectedOrigin = installedOrigin()
            val inheritedAboutFrame = sender.url == "about:blank" || sender.url == "about:srcdoc"
            val supportedUrl = sender.url.startsWith("http://") || sender.url.startsWith("https://") || inheritedAboutFrame
            if (connectedPort.name != NATIVE_APP || sender.session !== session || !supportedUrl) {
                log("[ERROR] Rejected bridge connection from ${sender.url}")
                connectedPort.disconnect()
                return
            }
            ports.add(connectedPort)
            if (sender.url.startsWith(expectedOrigin)) trustedPorts.add(connectedPort)
            connectedPort.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, sourcePort: WebExtension.Port) {
                    val json = message as? JSONObject ?: return
                    when (json.optString("type")) {
                        "frame-context" -> {
                            if (inheritedAboutFrame && isInstalledAppOrigin(json.optString("origin"))) {
                                trustedPorts.add(sourcePort)
                            }
                            postBridgeStatus(sourcePort)
                            val frameLabel = if (sender.isTopLevel) "top" else "frame"
                            log("[RUNTIME] Bridge connected: ${if (sourcePort in trustedPorts) "app" else "web"} ($frameLabel)")
                        }
                        "api" -> handleApi(json, sourcePort)
                        "console" -> log("[${json.optString("level", "log").uppercase()}] ${json.optString("message")}")
                        "error" -> log("[ERROR] ${json.optString("message")}")
                        "focus" -> log("[FOCUS] ${json.optString("element")}")
                        "media-state" -> {
                            if (json.optBoolean("active")) mediaActivePorts.add(sourcePort)
                            else mediaActivePorts.remove(sourcePort)
                            if (mediaActivePorts.isNotEmpty()) requestMediaAudioFocus() else abandonMediaAudioFocus()
                        }
                    }
                }

                override fun onDisconnect(disconnectedPort: WebExtension.Port) {
                    ports.remove(disconnectedPort)
                    trustedPorts.remove(disconnectedPort)
                    mediaActivePorts.remove(disconnectedPort)
                    if (mediaActivePorts.isEmpty()) abandonMediaAudioFocus()
                }
            })
            if (!inheritedAboutFrame) {
                postBridgeStatus(connectedPort)
                val frameLabel = if (sender.isTopLevel) "top" else "frame"
                log("[RUNTIME] Bridge connected: ${if (connectedPort in trustedPorts) "app" else "web"} ($frameLabel)")
            }
        }
    }

    private val promptDelegate = object : GeckoSession.PromptDelegate {
        override fun onFilePrompt(
            geckoSession: GeckoSession,
            prompt: GeckoSession.PromptDelegate.FilePrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
            pendingFilePrompt?.let { oldPrompt ->
                pendingFileResult?.complete(oldPrompt.dismiss())
            }
            val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
            pendingFilePrompt = prompt
            pendingFileResult = result

            val mimeTypes = prompt.mimeTypes?.filter(String::isNotBlank).orEmpty()
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                type = mimeTypes.singleOrNull() ?: "*/*"
                if (mimeTypes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                putExtra(
                    Intent.EXTRA_ALLOW_MULTIPLE,
                    prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE,
                )
            }
            return try {
                startActivityForResult(picker, REQUEST_FILE_PICKER)
                result
            } catch (error: Exception) {
                pendingFilePrompt = null
                pendingFileResult = null
                result.complete(prompt.dismiss())
                log("[ERROR] File picker unavailable: ${error.message}")
                result
            }
        }

        override fun onPopupPrompt(
            geckoSession: GeckoSession,
            prompt: GeckoSession.PromptDelegate.PopupPrompt,
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
            GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))
    }

    private val permissionDelegate = object : GeckoSession.PermissionDelegate {
        override fun onContentPermissionRequest(
            geckoSession: GeckoSession,
            permission: GeckoSession.PermissionDelegate.ContentPermission,
        ): GeckoResult<Int> {
            val installedOrigin = isInstalledAppOrigin(permission.uri)
            val externalOrigin = webOrigin(permission.uri)?.takeUnless { installedOrigin }
            return when (permission.permission) {
                GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> {
                    if (!hasManifestPermission("geolocation")) permissionResult(false, "geolocation")
                    else if (installedOrigin) permissionResult(true, "geolocation")
                    else if (externalOrigin != null) promptContentPermission(permission.uri, "geolocation", "access your location")
                    else permissionResult(false, "geolocation")
                }
                GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> {
                    if (!hasManifestPermission("desktop-notification", "notifications")) permissionResult(false, "notifications")
                    else if (installedOrigin) permissionResult(true, "notifications")
                    else if (externalOrigin != null) promptContentPermission(permission.uri, "notifications", "show notifications")
                    else permissionResult(false, "notifications")
                }
                GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE ->
                    permissionResult(webOrigin(permission.uri) != null, "persistent storage")
                GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE ->
                    permissionResult(true, "inaudible autoplay")
                GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ->
                    permissionResult(installedOrigin, "audible autoplay")
                else -> permissionResult(false, "web ${permission.permission}")
            }
        }

        override fun onAndroidPermissionsRequest(
            geckoSession: GeckoSession,
            permissions: Array<out String>?,
            callback: GeckoSession.PermissionDelegate.Callback,
        ) {
            val requested = permissions?.toList().orEmpty()
            val allowed = requested.isNotEmpty() && requested.all { permission ->
                when (permission) {
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.ACCESS_FINE_LOCATION -> hasManifestPermission("geolocation")
                    Manifest.permission.CAMERA -> hasManifestPermission("camera")
                    Manifest.permission.RECORD_AUDIO -> hasManifestPermission("audio-capture", "microphone")
                    else -> false
                }
            }
            if (!allowed) {
                callback.reject()
                return
            }
            val missing = requested.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isEmpty()) {
                callback.grant()
            } else {
                pendingGeckoPermission?.reject()
                pendingGeckoPermission = callback
                requestPermissions(missing.toTypedArray(), REQUEST_GECKO_PERMISSION)
            }
        }

        override fun onMediaPermissionRequest(
            geckoSession: GeckoSession,
            uri: String,
            video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            callback: GeckoSession.PermissionDelegate.MediaCallback,
        ) {
            val videoAllowed = video.isNullOrEmpty() || hasManifestPermission("camera")
            val audioAllowed = audio.isNullOrEmpty() || hasManifestPermission("audio-capture", "microphone")
            if (!videoAllowed || !audioAllowed || webOrigin(uri) == null) {
                log("[PERMISSION] media capture: denied")
                callback.reject()
                return
            }
            val grant = {
                log("[PERMISSION] media capture: granted")
                callback.grant(video?.firstOrNull(), audio?.firstOrNull())
            }
            if (isInstalledAppOrigin(uri)) {
                grant()
                return
            }
            val requestedCapabilities = buildList {
                if (!video.isNullOrEmpty()) add("camera")
                if (!audio.isNullOrEmpty()) add("microphone")
            }.joinToString(" and ")
            promptExternalPermission(uri, "media:$requestedCapabilities", "use your $requestedCapabilities") { allowed ->
                if (allowed) grant() else {
                    log("[PERMISSION] media capture: denied")
                    callback.reject()
                }
            }
        }
    }

    private fun permissionResult(allowed: Boolean, label: String): GeckoResult<Int> {
        log("[PERMISSION] $label: ${if (allowed) "granted" else "denied"}")
        return GeckoResult.fromValue(
            if (allowed) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
            else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
        )
    }

    private fun promptContentPermission(uri: String, key: String, description: String): GeckoResult<Int> {
        val result = GeckoResult<Int>()
        promptExternalPermission(uri, key, description) { allowed ->
            log("[PERMISSION] $key: ${if (allowed) "granted" else "denied"}")
            result.complete(
                if (allowed) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
            )
        }
        return result
    }

    private fun promptExternalPermission(uri: String, key: String, description: String, decision: (Boolean) -> Unit) {
        if (isInstalledAppOrigin(uri)) {
            decision(true)
            return
        }
        val resolvedOrigin = webOrigin(uri)
        if (resolvedOrigin == null) {
            decision(false)
            return
        }
        externalPermissionDecisions[resolvedOrigin]?.get(key)?.let {
            decision(it)
            return
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                decision(false)
                return@runOnUiThread
            }
            var completed = false
            fun completeDecision(allowed: Boolean) {
                if (completed) return
                completed = true
                externalPermissionDecisions.getOrPut(resolvedOrigin) { mutableMapOf() }[key] = allowed
                decision(allowed)
            }
            AlertDialog.Builder(this)
                .setTitle("Site permission")
                .setMessage("$resolvedOrigin wants to $description. Allow for this runtime session?")
                .setPositiveButton("Allow") { _, _ -> completeDecision(true) }
                .setNegativeButton("Deny") { _, _ -> completeDecision(false) }
                .setOnCancelListener { completeDecision(false) }
                .show()
        }
    }

    private fun handleApi(request: JSONObject, sourcePort: WebExtension.Port) {
        val callbackId = request.optString("callbackId")
        val api = request.optString("api")
        if (callbackId.isBlank() || api.isBlank()) return
        if (sourcePort !in trustedPorts) {
            respond(sourcePort, callbackId, false, error = "Native KaiOS APIs are restricted to the installed app origin")
            return
        }
        log("[API] $api")
        when (api) {
            "battery" -> respond(sourcePort, callbackId, true, JSONObject().put("level", batteryLevel()))
            "network" -> respond(sourcePort, callbackId, true, JSONObject().put("type", networkType()))
            "vibrate" -> {
                if (!requirePermission(sourcePort, callbackId, "vibration")) return
                val duration = request.optJSONObject("args")?.optLong("duration", 200L) ?: 200L
                vibrate(duration.coerceIn(1L, 10_000L))
                respond(sourcePort, callbackId, true, JSONObject().put("vibrated", true))
            }
            "location" -> {
                if (!requirePermission(sourcePort, callbackId, "geolocation")) return
                requestLocation(PendingApiCallback(callbackId, sourcePort))
            }
            "notification" -> {
                if (!requirePermission(sourcePort, callbackId, "desktop-notification", "notifications")) return
                val args = request.optJSONObject("args") ?: JSONObject()
                requestNotification(PendingNotification(
                    callbackId,
                    sourcePort,
                    args.optString("title", app.name),
                    args.optString("body"),
                ))
            }
            "wakeLockAcquire" -> {
                val topic = request.optJSONObject("args")?.optString("topic", "cpu") ?: "cpu"
                acquireWakeLock(topic)
                respond(sourcePort, callbackId, true, JSONObject().put("topic", topic))
            }
            "wakeLockRelease" -> {
                val topic = request.optJSONObject("args")?.optString("topic", "cpu") ?: "cpu"
                releaseWakeLock(topic)
                respond(sourcePort, callbackId, true, JSONObject().put("topic", topic))
            }
            else -> respond(sourcePort, callbackId, false, error = "API '$api' is unavailable")
        }
    }

    private fun requirePermission(
        sourcePort: WebExtension.Port,
        callbackId: String,
        vararg names: String,
    ): Boolean {
        if (hasManifestPermission(*names)) {
            log("[PERMISSION] ${names.first()}: granted")
            return true
        }
        log("[PERMISSION] ${names.first()}: denied")
        respond(sourcePort, callbackId, false, error = "Manifest permission '${names.first()}' is required")
        return false
    }

    private fun hasManifestPermission(vararg names: String): Boolean {
        val permissions = runCatching { JSONObject(app.permissionsJson) }.getOrDefault(JSONObject())
        return names.any(permissions::has)
    }

    private fun batteryLevel(): Double {
        val manager = getSystemService(BATTERY_SERVICE) as BatteryManager
        return (manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)) / 100.0
    }

    @Suppress("DEPRECATION")
    private fun networkType(): String {
        val info = (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetworkInfo
        return if (info?.isConnected == true) info.typeName.lowercase() else "offline"
    }

    @Suppress("DEPRECATION")
    private fun vibrate(duration: Long) {
        val vibrator = getSystemService(VIBRATOR_SERVICE) as Vibrator
        if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE))
        else vibrator.vibrate(duration)
    }

    private fun requestLocation(callback: PendingApiCallback) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            pendingLocationCallback = callback
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQUEST_LOCATION)
            return
        }
        clearActiveLocationRequest()
        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        val provider = when {
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (provider == null) {
            respond(callback.port, callback.callbackId, false, error = "No Android location provider is enabled")
            return
        }
        var completed = false
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (completed) return
                completed = true
                clearActiveLocationRequest()
                respond(callback.port, callback.callbackId, true, JSONObject()
                    .put("latitude", location.latitude)
                    .put("longitude", location.longitude)
                    .put("accuracy", location.accuracy))
            }
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            @Deprecated("Deprecated in Android") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        activeLocationManager = manager
        activeLocationListener = listener
        @Suppress("MissingPermission")
        manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        handler.postDelayed({
            if (completed || activeLocationListener !== listener) return@postDelayed
            val last = runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
            if (last != null) listener.onLocationChanged(last)
            else {
                completed = true
                clearActiveLocationRequest()
                respond(callback.port, callback.callbackId, false, error = "Location request timed out")
            }
        }, LOCATION_TIMEOUT_MS)
    }

    private fun clearActiveLocationRequest() {
        val manager = activeLocationManager
        val listener = activeLocationListener
        activeLocationManager = null
        activeLocationListener = null
        if (manager != null && listener != null) runCatching { manager.removeUpdates(listener) }
    }

    private fun requestNotification(notification: PendingNotification) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingNotification = notification
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
            return
        }
        showNotification(notification)
    }

    private fun showNotification(notification: PendingNotification) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "KaiOS applications", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") android.app.Notification.Builder(this)
        val built = builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(notification.title)
            .setContentText(notification.body)
            .setAutoCancel(true)
            .build()
        manager.notify(app.id.hashCode(), built)
        respond(notification.port, notification.callbackId, true, JSONObject().put("shown", true))
    }

    private fun sendKey(key: String, phase: String, repeat: Boolean) {
        log("[KEY] $key${if (repeat) " (repeat)" else ""}")
        val message = JSONObject()
            .put("type", "key")
            .put("key", key)
            .put("phase", phase)
            .put("repeat", repeat)
        ports.toList().forEach { connectedPort ->
            runCatching { connectedPort.postMessage(message) }
        }
    }

    private fun respond(
        targetPort: WebExtension.Port,
        callbackId: String,
        success: Boolean,
        data: JSONObject? = null,
        error: String? = null,
    ) {
        if (targetPort !in ports) return
        runCatching {
            targetPort.postMessage(JSONObject()
                .put("type", "response")
                .put("callbackId", callbackId)
                .put("success", success)
                .put("data", data ?: JSONObject.NULL)
                .put("error", error ?: JSONObject.NULL))
        }
    }

    private fun applyManifestOrientation(value: String) {
        requestedOrientation = when (value.lowercase()) {
            "portrait", "portrait-primary", "portrait-secondary" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            "landscape", "landscape-primary", "landscape-secondary" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun acquireWakeLock(topic: String) {
        wakeLockReferences++
        if (wakeLock?.isHeld != true) {
            val manager = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:kai-runtime").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        if (topic.equals("screen", true)) {
            screenWakeLockReferences++
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun releaseWakeLock(topic: String) {
        if (wakeLockReferences > 0) wakeLockReferences--
        if (topic.equals("screen", true) && screenWakeLockReferences > 0) {
            screenWakeLockReferences--
            if (screenWakeLockReferences == 0) window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if (wakeLockReferences == 0) {
            wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
            wakeLock = null
        }
    }

    private fun releaseAllWakeLocks() {
        wakeLockReferences = 0
        screenWakeLockReferences = 0
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        wakeLock = null
    }

    private fun installedOrigin() = "http://127.0.0.1:${app.port}/"

    private fun webOrigin(uri: String): String? = runCatching {
        val parsed = Uri.parse(uri)
        val scheme = parsed.scheme?.lowercase() ?: return@runCatching null
        if (scheme != "http" && scheme != "https") return@runCatching null
        val host = parsed.host?.lowercase() ?: return@runCatching null
        val defaultPort = if (scheme == "https") 443 else 80
        val port = parsed.port.takeIf { it >= 0 } ?: defaultPort
        "$scheme://$host:$port"
    }.getOrNull()

    private fun isInstalledAppOrigin(uri: String): Boolean =
        webOrigin(uri) == webOrigin(installedOrigin())

    private fun log(line: String) {
        runOnUiThread {
            consoleLines.addLast(line)
            while (consoleLines.size > 80) consoleLines.removeFirst()
            if (::console.isInitialized) console.text = consoleLines.joinToString("\n")
        }
    }

    private fun hardwareKey(code: Int): String? = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> "ArrowUp"
        KeyEvent.KEYCODE_DPAD_DOWN -> "ArrowDown"
        KeyEvent.KEYCODE_DPAD_LEFT -> "ArrowLeft"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "ArrowRight"
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "Enter"
        KeyEvent.KEYCODE_0 -> "0"
        KeyEvent.KEYCODE_1 -> "1"
        KeyEvent.KEYCODE_2 -> "2"
        KeyEvent.KEYCODE_3 -> "3"
        KeyEvent.KEYCODE_4 -> "4"
        KeyEvent.KEYCODE_5 -> "5"
        KeyEvent.KEYCODE_6 -> "6"
        KeyEvent.KEYCODE_7 -> "7"
        KeyEvent.KEYCODE_8 -> "8"
        KeyEvent.KEYCODE_9 -> "9"
        KeyEvent.KEYCODE_STAR -> "*"
        KeyEvent.KEYCODE_POUND -> "#"
        KeyEvent.KEYCODE_DEL -> "Backspace"
        else -> null
    }

    private fun compactButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        textSize = 11f
        setTextColor(ACCENT)
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(8), 0, dp(8), 0)
        background = null
        setOnClickListener { action() }
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private data class PendingApiCallback(
        val callbackId: String,
        val port: WebExtension.Port,
    )

    private data class PendingNotification(
        val callbackId: String,
        val port: WebExtension.Port,
        val title: String,
        val body: String,
    )

    companion object {
        private const val LEGACY_PORTRAIT_WIDTH = 240
        private const val LEGACY_PORTRAIT_HEIGHT = 320
        private const val MAX_KEYPAD_SCAN_FILES = 128
        private const val MAX_KEYPAD_SCAN_FILE_BYTES = 2L * 1024 * 1024
        private val KEYPAD_SCAN_EXTENSIONS = setOf("js", "mjs", "html", "htm")
        private val KEYPAD_USAGE_REGEX = Regex(
            """(?:addEventListener\s*\(\s*["']key(?:down|up|press)|onkey(?:down|up|press)|keyCode|SoftLeft|SoftRight|Arrow(?:Up|Down|Left|Right)|Backspace|EndCall)""",
            RegexOption.IGNORE_CASE,
        )
        const val EXTRA_APP_ID = "app_id"
        private const val EXTENSION_URI = "resource://android/assets/extensions/kai-runtime/"
        private const val EXTENSION_ID = "kai-runtime@example.com"
        private const val NATIVE_APP = "kaiRuntime"
        private const val CHANNEL_ID = "kai_apps"
        private const val KAIOS_USER_AGENT =
            "Mozilla/5.0 (Mobile; KaiOS 3.0; rv:152.0) Gecko/152.0 Firefox/152.0"
        private const val REQUEST_LOCATION = 201
        private const val REQUEST_NOTIFICATIONS = 202
        private const val REQUEST_GECKO_PERMISSION = 203
        private const val REQUEST_FILE_PICKER = 204
        private const val KEY_LONG_PRESS_MS = 450L
        private const val KEY_REPEAT_MS = 90L
        private const val TOOLBAR_AUTO_HIDE_MS = 3_200L
        private const val LOCATION_TIMEOUT_MS = 10_000L
        private val BACKGROUND = Color.rgb(12, 18, 16)
        private val ACCENT = Color.rgb(242, 184, 75)
    }
}
