package tv.smartchannel

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * The accessibility service behind RemoteButtons: sees remote button presses before the box acts on them, and hands
 * the ones the box would otherwise keep (Guide, the programmable buttons) to Smart Channel while it's on screen.
 * Switched on by the household in the box's Accessibility settings ("Smart Channel buttons"). Reads no screen content.
 */
class KeyWatcher : AccessibilityService() {
    override fun onServiceConnected() { Engine.note("button watcher: on") }
    override fun onKeyEvent(event: KeyEvent): Boolean = RemoteButtons.deliver(event)
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
