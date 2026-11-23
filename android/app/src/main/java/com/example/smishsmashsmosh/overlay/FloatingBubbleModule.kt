package com.example.smishsmashsmosh.overlay

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.modules.core.DeviceEventManagerModule

class FloatingBubbleModule(private val reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    init {
        activeReactContext = reactContext
    }

    companion object {
        const val EVENT_SCREEN_CAPTURED = "SmishBubbleScreenCaptured"

        @Volatile
        private var activeReactContext: ReactApplicationContext? = null

        fun emitScreenCapturedToJS(content: ExtractedScreenContent): Boolean {
            val ctx = activeReactContext ?: return false
            if (!ctx.hasActiveReactInstance()) return false
            try {
                val linksArray = Arguments.createArray().apply {
                    content.links.forEach { pushString(it) }
                }
                val map = Arguments.createMap().apply {
                    putString("packageName", content.packageName)
                    putString("detectedType", content.detectedType)
                    putString("sender", content.sender)
                    putString("subject", content.subject)
                    putString("bodyText", content.bodyText)
                    putArray("links", linksArray)
                }
                ctx.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                    .emit(EVENT_SCREEN_CAPTURED, map)
                return true
            } catch (_: Exception) {
                return false
            }
        }
    }

    override fun getName(): String = "FloatingBubbleModule"

    @ReactMethod
    fun addListener(eventName: String) {
        // Necesar pentru NativeEventEmitter din React Native
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // Necesar pentru NativeEventEmitter din React Native
    }

    private fun checkOverlayPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(reactContext)
        } else {
            true
        }
    }

    private fun checkAccessibilityEnabled(): Boolean {
        if (SmishAccessibilityService.instance != null) return true
        val expectedComponent = ComponentName(reactContext, SmishAccessibilityService::class.java)
        val enabledServices = Settings.Secure.getString(
            reactContext.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val componentStr = splitter.next()
            val enabledComponent = ComponentName.unflattenFromString(componentStr)
            if (enabledComponent != null && enabledComponent == expectedComponent) {
                return true
            }
        }
        return false
    }

    @ReactMethod
    fun getStatus(promise: Promise) {
        try {
            val map = Arguments.createMap().apply {
                putBoolean("canDrawOverlays", checkOverlayPermission())
                putBoolean("accessibilityEnabled", checkAccessibilityEnabled())
                putBoolean("bubbleRunning", FloatingBubbleService.isRunning)
            }
            promise.resolve(map)
        } catch (e: Exception) {
            promise.reject("ERR_STATUS", e.message, e)
        }
    }

    @ReactMethod
    fun openOverlayPermissionSettings(promise: Promise) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${reactContext.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                reactContext.startActivity(intent)
            }
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("ERR_OVERLAY_SETTINGS", e.message, e)
        }
    }

    @ReactMethod
    fun openAccessibilitySettings(promise: Promise) {
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            reactContext.startActivity(intent)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("ERR_ACCESSIBILITY_SETTINGS", e.message, e)
        }
    }

    @ReactMethod
    fun syncTheme(darkMode: Boolean, promise: Promise) {
        try {
            FloatingBubbleService.darkMode = darkMode
            FloatingBubbleService.instance?.updateTheme(darkMode)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("ERR_SYNC_THEME", e.message, e)
        }
    }

    /** Apelat din TypeScript dupa ce analiza, salvarea in SQLite si vibratia s-au executat in React Native */
    @ReactMethod
    fun showVerdictPopup(
        status: String,
        title: String,
        subtitle: String,
        advice: String,
        reasons: ReadableArray,
        extractedPreview: String?,
        vibrate: Boolean,
        promise: Promise
    ) {
        try {
            val reasonsList = mutableListOf<String>()
            for (i in 0 until reasons.size()) {
                val item = reasons.getString(i)
                if (!item.isNullOrBlank()) {
                    reasonsList.add(item)
                }
            }
            FloatingBubbleService.instance?.displayVerdictFromJS(
                status = status,
                title = title,
                subtitle = subtitle,
                advice = advice,
                reasons = reasonsList,
                extractedPreview = extractedPreview,
                vibrate = vibrate
            )
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("ERR_SHOW_POPUP", e.message, e)
        }
    }

    @ReactMethod
    fun startBubble(promise: Promise) {
        try {
            if (!checkOverlayPermission()) {
                promise.resolve(false)
                return
            }
            val intent = Intent(reactContext, FloatingBubbleService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                reactContext.startForegroundService(intent)
            } else {
                reactContext.startService(intent)
            }
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("ERR_START_BUBBLE", e.message, e)
        }
    }

    @ReactMethod
    fun stopBubble(promise: Promise) {
        try {
            val intent = Intent(reactContext, FloatingBubbleService::class.java)
            reactContext.stopService(intent)
            promise.resolve(true)
        } catch (e: Exception) {
            promise.reject("ERR_STOP_BUBBLE", e.message, e)
        }
    }
}
