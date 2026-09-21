package com.wonder.remote.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.WindowMetrics
import android.view.accessibility.AccessibilityEvent

class TouchAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "TouchAccessibility"
        var instance: TouchAccessibilityService? = null
            private set

        var onSecureWindowStateChanged: ((Boolean) -> Unit)? = null
    }

    private var screenWidth: Int = 1080
    private var screenHeight: Int = 2400

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        updateScreenDimensions()
        Log.i(TAG, "TouchAccessibilityService connected and ready for gesture dispatch.")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance == this) instance = null
    }

    override fun onInterrupt() {
        Log.w(TAG, "TouchAccessibilityService interrupted.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Problem 1: Detect sensitive / protected screens
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val packageName = event.packageName?.toString() ?: ""
            // Detect if user entered known banking, password manager, or system security screens
            val isLikelySecure = packageName.contains("password", ignoreCase = true) ||
                    packageName.contains("authenticator", ignoreCase = true) ||
                    packageName.contains("vault", ignoreCase = true)
            onSecureWindowStateChanged?.invoke(isLikelySecure)
        }
    }

    /**
     * Bug 13 Fix: Use WindowMetrics on API 30+ instead of deprecated defaultDisplay.getRealMetrics()
     */
    private fun updateScreenDimensions() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics: WindowMetrics = wm.currentWindowMetrics
            val bounds: Rect = metrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val displayMetrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(displayMetrics)
            screenWidth = displayMetrics.widthPixels
            screenHeight = displayMetrics.heightPixels
        }
    }

    /**
     * Bug 11 Fix: Creates a tiny path (moveTo + lineTo with 0.5px offset) instead of a
     * degenerate zero-length path that some OEMs silently reject.
     * Uses normalized percentage coordinates (0.0 to 1.0) for rotation safety (Problem 5).
     */
    fun performTap(normX: Float, normY: Float) {
        updateScreenDimensions()

        // 1. Intercept bottom system navigation bar (bottom 6.5% of display)
        // Android blocks synthetic gestures directly on system nav bar windows,
        // so we trigger the global actions directly.
        if (normY >= 0.935f) {
            when {
                normX < 0.35f -> {
                    Log.i(TAG, "Nav bar tap on left button (x=$normX, y=$normY) -> GLOBAL_ACTION_RECENTS")
                    performGlobalAction(GLOBAL_ACTION_RECENTS)
                    return
                }
                normX in 0.35f..0.65f -> {
                    Log.i(TAG, "Nav bar tap on center button (x=$normX, y=$normY) -> GLOBAL_ACTION_HOME")
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    return
                }
                else -> {
                    Log.i(TAG, "Nav bar tap on right button (x=$normX, y=$normY) -> GLOBAL_ACTION_BACK")
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    return
                }
            }
        }

        // 2. Normal screen tap: use 75ms duration (optimal for Android ViewConfiguration tap timeout)
        val realX = (normX.coerceIn(0f, 1f) * screenWidth).coerceIn(1f, (screenWidth - 2).toFloat())
        val realY = (normY.coerceIn(0f, 1f) * screenHeight).coerceIn(1f, (screenHeight - 2).toFloat())

        val path = Path().apply {
            moveTo(realX, realY)
            lineTo(realX + 1.0f, realY + 1.0f) // Non-degenerate path
        }

        val stroke = GestureDescription.StrokeDescription(path, 0, 75)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGesture(gesture, null, null)
    }

    /**
     * Executes a swipe or drag gesture between two points.
     * Duration between 220ms - 400ms ensures Launcher & ViewPager recognize page flips.
     */
    fun performSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long = 300) {
        updateScreenDimensions()

        // Detect if user is pulling down from top status bar (top 12% of screen)
        if (startY < 0.12f && endY > 0.18f) {
            Log.i(TAG, "Pulled down from top status bar -> GLOBAL_ACTION_QUICK_SETTINGS")
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            return
        }

        val fromX = (startX.coerceIn(0f, 1f) * screenWidth).coerceIn(4f, (screenWidth - 5).toFloat())
        val fromY = (startY.coerceIn(0f, 1f) * screenHeight).coerceIn(4f, (screenHeight - 5).toFloat())
        val toX = (endX.coerceIn(0f, 1f) * screenWidth).coerceIn(4f, (screenWidth - 5).toFloat())
        val toY = (endY.coerceIn(0f, 1f) * screenHeight).coerceIn(4f, (screenHeight - 5).toFloat())

        val path = Path().apply {
            moveTo(fromX, fromY)
            lineTo(toX, toY)
        }

        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(200, 450))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGesture(gesture, null, null)
    }

    /**
     * Bug 12 Fix: Added VOLUME_UP and VOLUME_DOWN global actions
     * Executes Android system navigation keys
     */
    fun performGlobalKeyAction(actionKey: String) {
        when (actionKey.uppercase()) {
            "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "RECENTS" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "NOTIFICATIONS" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "QUICK_SETTINGS" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "POWER" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                }
            }
            "VOLUME_UP" -> {
                // Accessibility global actions don't have direct volume control,
                // but we can use AudioManager for this purpose
                try {
                    val audioManager = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                    audioManager.adjustStreamVolume(
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_RAISE,
                        android.media.AudioManager.FLAG_SHOW_UI
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Volume up failed: ${e.message}")
                }
            }
            "VOLUME_DOWN" -> {
                try {
                    val audioManager = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                    audioManager.adjustStreamVolume(
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_LOWER,
                        android.media.AudioManager.FLAG_SHOW_UI
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Volume down failed: ${e.message}")
                }
            }
            else -> Log.w(TAG, "Unknown global key: $actionKey")
        }
    }

    /**
     * Pastes text into the active focused field via Android Clipboard (Problem 8)
     */
    fun injectText(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("RemoteInput", text)
        clipboard.setPrimaryClip(clip)

        // Try pasting via accessibility focus if available
        try {
            rootInActiveWindow?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.let { node ->
                val arguments = android.os.Bundle().apply {
                    putCharSequence(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        text
                    )
                }
                node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            }
        } catch (e: Exception) {
            Log.w(TAG, "injectText via accessibility failed, text is in clipboard: ${e.message}")
        }
    }
}
