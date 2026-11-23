package com.example.smishsmashsmosh.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.smishsmashsmosh.MainActivity
import kotlin.math.abs

class FloatingBubbleService : Service() {

    companion object {
        const val CHANNEL_ID = "smish_floating_bubble_channel"
        const val NOTIFICATION_ID = 4201
        const val ACTION_STOP = "com.example.smishsmashsmosh.ACTION_STOP_BUBBLE"

        @Volatile
        var instance: FloatingBubbleService? = null
            private set

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var darkMode: Boolean = false
    }

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bubbleView: View? = null
    private var bubbleBadgeText: TextView? = null
    private var popupOverlayView: View? = null
    private var isScanning = false
    private var hasUserMovedBubble = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        isRunning = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        isRunning = false
        removePopup()
        removeBubble()
        super.onDestroy()
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    fun updateTheme(isDark: Boolean) {
        darkMode = isDark
        mainHandler.post {
            removeBubble()
            showBubble()
        }
    }

    private fun showBubble() {
        if (bubbleView != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        val size = dp(62)
        val container = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(size, size)
        }

        val bubbleBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#4F46E5"))
            setStroke(dp(2), if (darkMode) Color.parseColor("#818CF8") else Color.WHITE)
        }

        val circleLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = bubbleBg
            elevation = dp(8).toFloat()
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        val titleTv = TextView(this).apply {
            text = "SCAN"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
        }

        val subTv = TextView(this).apply {
            text = "SMISH"
            setTextColor(Color.parseColor("#E0E7FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
        }

        circleLayout.addView(titleTv)
        circleLayout.addView(subTv)
        bubbleBadgeText = titleTv
        container.addView(circleLayout, FrameLayout.LayoutParams(size, size))

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - dp(76)
            y = resources.displayMetrics.heightPixels / 3
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isClick = false

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isClick = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > dp(8) || abs(dy) > dp(8)) {
                        isClick = false
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    try {
                        windowManager.updateViewLayout(container, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (isClick) {
                        onBubbleTapped()
                    } else {
                        hasUserMovedBubble = true
                        val screenW = resources.displayMetrics.widthPixels
                        params.x = if (params.x + size / 2 < screenW / 2) dp(10) else screenW - size - dp(10)
                        params.y = params.y.coerceIn(dp(48), resources.displayMetrics.heightPixels - dp(120))
                        try {
                            windowManager.updateViewLayout(container, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(container, params)
            bubbleView = container
        } catch (_: Exception) {
        }
    }

    private fun removeBubble() {
        bubbleView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        bubbleView = null
        bubbleBadgeText = null
    }

    private fun onBubbleTapped() {
        if (isScanning) return

        if (popupOverlayView != null) {
            removePopup()
            return
        }

        val accessibility = SmishAccessibilityService.instance
        if (accessibility == null) {
            showOverlayPopup(
                status = "UNKNOWN",
                title = "ACTIVARE NECESARA",
                subtitle = "Serviciul de citire ecran nu este activ",
                advice = "Activeaza serviciul SmishSmashSmosh din Setari Accesibilitate pentru ca React Native sa primeasca textul de pe ecran.",
                reasons = listOf("Apasa butonul de mai jos pentru a deschide Setarile de Accesibilitate."),
                extractedPreview = null,
                actionLabel = "Deschide Setari Accesibilitate",
                onAction = {
                    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                }
            )
            return
        }

        isScanning = true
        bubbleBadgeText?.text = "..."

        // Calculam coordonata Y absoluta pe ecran a centrului bulei (doar daca utilizatorul a mutat bula)
        val targetCenterY: Int? = if (hasUserMovedBubble) {
            bubbleView?.let { view ->
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                loc[1] + view.height / 2
            }
        } else {
            null
        }

        mainHandler.postDelayed({
            val extracted = accessibility.captureScreenContent(this@FloatingBubbleService, targetCenterY)
            if (extracted == null || extracted.bodyText.isBlank()) {
                isScanning = false
                bubbleBadgeText?.text = "SCAN"
                showOverlayPopup(
                    status = "UNKNOWN",
                    title = "NICIUN TEXT GASIT",
                    subtitle = "Nu am detectat niciun mesaj pe ecran",
                    advice = "Deschide un mesaj SMS sau un email pe ecran si apasa din nou pe bula plutitoare.",
                    reasons = emptyList(),
                    extractedPreview = null
                )
                return@postDelayed
            }

            // Trimite datele extrase direct catre React Native (TypeScript)!
            val sent = FloatingBubbleModule.emitScreenCapturedToJS(extracted)
            if (!sent) {
                isScanning = false
                bubbleBadgeText?.text = "SCAN"
                showOverlayPopup(
                    status = "UNKNOWN",
                    title = "PORNESTE APLICATIA",
                    subtitle = "Motorul React Native nu este pornit in fundal",
                    advice = "Deschide aplicatia SmishSmashSmosh o data pentru a tine motorul React Native activ.",
                    reasons = emptyList(),
                    extractedPreview = null
                )
            }
        }, 50)
    }

    /** Apelat din React Native (TypeScript) dupa ce analiza si salvarea in SQLite s-au terminat! */
    fun displayVerdictFromJS(
        status: String,
        title: String,
        subtitle: String,
        advice: String,
        reasons: List<String>,
        extractedPreview: String?,
        vibrate: Boolean = true
    ) {
        mainHandler.post {
            isScanning = false
            bubbleBadgeText?.text = "SCAN"
            if (vibrate) {
                triggerVibrationForStatus(status)
            }
            showOverlayPopup(
                status = status,
                title = title,
                subtitle = subtitle,
                advice = advice,
                reasons = reasons,
                extractedPreview = extractedPreview
            )
        }
    }

    private fun triggerVibrationForStatus(status: String) {
        val pattern = when (status) {
            "SAFE" -> longArrayOf(0, 100)
            "SUSPICIOUS" -> longArrayOf(0, 250, 150, 250)
            "DANGER" -> longArrayOf(0, 600, 150, 600, 150, 600)
            else -> return
        }
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, -1)
            }
        } catch (_: Exception) {
        }
    }

    private fun showOverlayPopup(
        status: String,
        title: String,
        subtitle: String,
        advice: String,
        reasons: List<String>,
        extractedPreview: String?,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        removePopup()

        val dark = darkMode
        val accentColor = when (status) {
            "SAFE" -> Color.parseColor(if (dark) "#22C55E" else "#15803D")
            "SUSPICIOUS" -> Color.parseColor(if (dark) "#F59E0B" else "#D97706")
            "DANGER" -> Color.parseColor(if (dark) "#EF4444" else "#DC2626")
            else -> Color.parseColor("#4F46E5")
        }

        val cardBgColor = Color.parseColor(if (dark) "#1E293B" else "#FFFFFF")
        val textPrimaryColor = Color.parseColor(if (dark) "#F8FAFC" else "#0F172A")
        val textSecondaryColor = Color.parseColor(if (dark) "#94A3B8" else "#64748B")
        val subtleBgColor = Color.parseColor(if (dark) "#0F172A" else "#F8FAFC")

        // Orice apasare in afara cardului inchide popup-ul
        val backdrop = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#88000000"))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                removePopup()
            }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(cardBgColor)
                setStroke(dp(2), accentColor)
            }
            elevation = dp(12).toFloat()
            setPadding(dp(20), dp(18), dp(20), dp(18))
            isClickable = true
        }

        val badgeView = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(accentColor)
            }
        }
        card.addView(
            badgeView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        if (subtitle.isNotBlank()) {
            val subTv = TextView(this).apply {
                text = subtitle
                setTextColor(textSecondaryColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(0, dp(10), 0, 0)
            }
            card.addView(subTv)
        }

        val adviceTv = TextView(this).apply {
            text = advice
            setTextColor(textPrimaryColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(6))
        }
        card.addView(adviceTv)

        for (reason in reasons) {
            val reasonTv = TextView(this).apply {
                text = "- $reason"
                setTextColor(textPrimaryColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(10).toFloat()
                    setColor(subtleBgColor)
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
            card.addView(reasonTv, lp)
        }

        if (!extractedPreview.isNullOrBlank()) {
            val previewTv = TextView(this).apply {
                text = "Text scanat: ${extractedPreview.replace("\n", " ")}"
                setTextColor(textSecondaryColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(10), 0, 0)
            }
            card.addView(previewTv)
        }

        if (!actionLabel.isNullOrBlank() && onAction != null) {
            val actionBtn = TextView(this).apply {
                text = actionLabel
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.parseColor("#4F46E5"))
                }
                setOnClickListener {
                    removePopup()
                    onAction.invoke()
                }
            }
            val btnParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(14)
            }
            card.addView(actionBtn, btnParams)
        }

        val dismissHint = TextView(this).apply {
            text = "Apasa oriunde in afara ferestrei pentru a inchide"
            setTextColor(textSecondaryColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        }
        card.addView(dismissHint)

        val cardParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            leftMargin = dp(22)
            rightMargin = dp(22)
        }
        backdrop.addView(card, cardParams)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val popupLayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        try {
            windowManager.addView(backdrop, popupLayoutParams)
            popupOverlayView = backdrop
        } catch (_: Exception) {
        }
    }

    private fun removePopup() {
        popupOverlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        popupOverlayView = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Bula Plutitoare Anti-Phishing",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Mentine bula plutitoare activa peste alte aplicatii"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val openPending = PendingIntent.getActivity(this, 0, openAppIntent, pendingFlags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("SmishSmashSmosh este activ")
            .setContentText("Apasa pe bula plutitoare din orice aplicatie pentru a scana ecranul")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openPending)
            .setOngoing(true)
            .build()
    }
}
