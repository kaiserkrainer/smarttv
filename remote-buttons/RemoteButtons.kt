// RemoteButtons: a drop-in for Android TV apps that lets your app use remote buttons the box keeps for itself.
//
// Some boxes take certain buttons before any app sees them (on a Formuler box: Guide, and the three programmable
// buttons). An accessibility service sees every button press before the box acts on it, so this file adds one that
// hands those presses to your app while it's on screen. Nothing else: it reads no screen content and no typing.
//
// The household switches it on once, in the box's Settings > Accessibility (RemoteButtons.openSettings() takes them
// there). Until then your app works as before, just without those buttons.
//
// Setup: add this file, res/xml/remote_buttons.xml, the strings and the manifest entry (see README.md), then:
//
//     override fun onResume() {
//         super.onResume()
//         RemoteButtons.attach(this) { e ->
//             when (e.keyCode) {
//                 KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_12 -> { if (e.action == KeyEvent.ACTION_DOWN) openGuide(); true }
//                 KeyEvent.KEYCODE_F1 -> { if (e.action == KeyEvent.ACTION_DOWN) shortcutOne(); true }
//                 else -> false             // everything else reaches your activity's onKeyDown as normal
//             }
//         }
//     }
//     override fun onPause() { RemoteButtons.detach(this); super.onPause() }
//
// Return true only for the buttons you take. Normal buttons (D-pad, OK, Back, channel, colours) already reach your
// activity; taking them here as well would make them arrive twice.
package remotebuttons

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

object RemoteButtons {
    /** Called on the main thread for each key-down and key-up. Return true if your app took the press. */
    fun interface Listener { fun onButton(event: KeyEvent): Boolean }

    /** Sees every press while the service is on, whoever is on screen, and never takes one: for finding out what a
     *  remote sends (log `KeyEvent.keyCodeToString(event.keyCode)` and `event.scanCode`). */
    @Volatile var spy: ((KeyEvent) -> Unit)? = null

    @Volatile private var owner: Any? = null
    @Volatile private var listener: Listener? = null
    private val taken = mutableSetOf<Int>()          // key-downs taken, so their key-ups are taken too

    /** Buttons never taken from the box, whatever a listener says: people need them to get out and to switch off. */
    private val NEVER = setOf(KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_WAKEUP)

    /** Start receiving presses: call in onResume. One listener at a time; the newest wins. */
    fun attach(owner: Any, listener: Listener) {
        synchronized(this) { this.owner = owner; this.listener = listener; taken.clear() }
    }

    /** Stop receiving presses: call in onPause, so the buttons go back to the box when your app isn't on screen. */
    fun detach(owner: Any) {
        synchronized(this) { if (this.owner === owner) { this.owner = null; listener = null; taken.clear() } }
    }

    /** Whether the household has switched the service on. */
    fun isEnabled(ctx: Context): Boolean {
        val me = ComponentName(ctx, RemoteButtonsService::class.java)
        val on = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return on.split(':').any { it.equals(me.flattenToString(), true) || it.equals(me.flattenToShortString(), true) }
    }

    /** Opens the box's Accessibility settings, where the service is switched on. */
    fun openSettings(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    internal fun deliver(event: KeyEvent): Boolean {
        runCatching { spy?.invoke(event) }
        if (event.keyCode in NEVER) return false
        val l = synchronized(this) { listener } ?: return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                val took = runCatching { l.onButton(event) }.getOrDefault(false)
                synchronized(this) { if (took) taken += event.keyCode else taken -= event.keyCode }
                took
            }
            KeyEvent.ACTION_UP -> {
                val wasTaken = synchronized(this) { taken.remove(event.keyCode) }
                if (wasTaken) { runCatching { l.onButton(event) }; true } else false
            }
            else -> false
        }
    }
}

/** The accessibility service itself: declared in the manifest, switched on by the household. */
class RemoteButtonsService : AccessibilityService() {
    override fun onKeyEvent(event: KeyEvent): Boolean = RemoteButtons.deliver(event)
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
