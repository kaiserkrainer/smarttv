// Smart Channel's copy of the RemoteButtons drop-in (see /remote-buttons): remote buttons the box keeps for itself
// (on a Formuler: Guide = KEYCODE_12, the three programmable buttons = F1, F2, F3) reach PlayerActivity through the
// KeyWatcher accessibility service, switched on once in the box's Accessibility settings ("Smart Channel buttons").
package tv.smartchannel

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent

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
        val me = ComponentName(ctx, KeyWatcher::class.java)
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
