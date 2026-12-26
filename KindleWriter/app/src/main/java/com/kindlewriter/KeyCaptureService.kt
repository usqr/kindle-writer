package com.kindlewriter

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Accessibility service that captures BT keyboard input even when screen is locked.
 * User must enable this in Settings > Accessibility > Kindle Writer.
 */
class KeyCaptureService : AccessibilityService() {

    override fun onKeyEvent(event: KeyEvent): Boolean {
        // Only capture key DOWN events
        if (event.action != KeyEvent.ACTION_DOWN) return false

        // Don't capture volume, power, etc.
        val kc = event.keyCode
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN ||
            kc == KeyEvent.KEYCODE_POWER || kc == KeyEvent.KEYCODE_BACK ||
            kc == KeyEvent.KEYCODE_HOME || kc == KeyEvent.KEYCODE_APP_SWITCH) {
            return false
        }

        // Only capture when server is active
        if (!WriterState.isActive) return false

        // Ctrl+S = save (works with screen locked)
        if (event.isCtrlPressed && kc == KeyEvent.KEYCODE_S) {
            Saver.saveAsync()
            return true
        }

        val key = when (kc) {
            KeyEvent.KEYCODE_DEL -> "Backspace"
            KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
            KeyEvent.KEYCODE_ENTER -> "Enter"
            KeyEvent.KEYCODE_TAB -> "Tab"
            KeyEvent.KEYCODE_DPAD_LEFT -> "ArrowLeft"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "ArrowRight"
            KeyEvent.KEYCODE_DPAD_UP -> "ArrowUp"
            KeyEvent.KEYCODE_DPAD_DOWN -> "ArrowDown"
            KeyEvent.KEYCODE_MOVE_HOME -> "Home"
            KeyEvent.KEYCODE_MOVE_END -> "End"
            KeyEvent.KEYCODE_SPACE -> " "
            else -> {
                val char = event.unicodeChar.toChar()
                if (char.code > 31) {
                    WriterState.processKey(char.toString(), event.isCtrlPressed, event.isAltPressed)
                    return true
                }
                return false
            }
        }

        WriterState.processKey(key, event.isCtrlPressed)
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
