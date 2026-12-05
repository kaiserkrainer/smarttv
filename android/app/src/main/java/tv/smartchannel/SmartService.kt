package tv.smartchannel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.IBinder
import org.json.JSONObject

/** Runs in the background on the box: the tablet app's web server, guide refreshes and moving on when a show ends (see Host). */
class SmartService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AndroidPlatform.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("smart", "Smart Channel", NotificationManager.IMPORTANCE_MIN))
        startForeground(1, Notification.Builder(this, "smart").setContentTitle("Smart Channel")
            .setContentText("Ready").setSmallIcon(android.R.drawable.ic_media_play).build())
        Host.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() { Host.stop(); super.onDestroy() }

    companion object {
        fun ensure(ctx: Context) { ctx.startForegroundService(Intent(ctx, SmartService::class.java)) }
    }
}

/** The TV box's side of what the engine needs: its player screen, its volume, its network address. */
object AndroidPlatform : Platform {
    fun init(ctx: Context) = Engine.init(ctx, this)

    override fun openPlayer() {
        Engine.app.startActivity(Intent(Engine.app, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun afterStop(openMyTvOnline: Boolean) {
        if (openMyTvOnline) Engine.app.packageManager.getLaunchIntentForPackage("tv.formuler.mol3.real")?.let {
            Engine.app.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun lanIp(): String? = runCatching {
        val cm = Engine.app.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.map { it.address }?.firstOrNull { it is java.net.Inet4Address }?.hostAddress
    }.getOrNull() ?: Host.guessLanIp()

    override fun key(name: String) { (Engine.ui as? PlayerActivity)?.key(name) }

    override val installedAt: Long
        get() = runCatching { Engine.app.packageManager.getPackageInfo(Engine.app.packageName, 0).lastUpdateTime }.getOrDefault(0L)

    // the box's volume for the tablet/phone slider; falls back to the player's own volume when the box volume is fixed
    private val am get() = Engine.app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private const val STEPS = 20
    @Volatile private var gain = 1f
    private const val MUSIC = AudioManager.STREAM_MUSIC

    override fun volume(): JSONObject = if (am.isVolumeFixed) JSONObject().put("level", Math.round(gain * STEPS)).put("max", STEPS).put("muted", gain == 0f)
        else JSONObject().put("level", am.getStreamVolume(MUSIC)).put("max", am.getStreamMaxVolume(MUSIC)).put("muted", am.isStreamMute(MUSIC))

    override fun setVolume(level: Int) {
        if (am.isVolumeFixed) { gain = level.coerceIn(0, STEPS) / STEPS.toFloat(); (Engine.ui as? PlayerActivity)?.setGain(gain) }
        else am.setStreamVolume(MUSIC, level.coerceIn(0, am.getStreamMaxVolume(MUSIC)), AudioManager.FLAG_SHOW_UI)
    }

    override fun toggleMute() {
        if (am.isVolumeFixed) { gain = if (gain > 0f) 0f else 1f; (Engine.ui as? PlayerActivity)?.setGain(gain) }
        else am.adjustStreamVolume(MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
    }
}

/** Starts the background service when the box boots, so the tablet app works straight away. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == "tv.smartchannel.START") SmartService.ensure(ctx)
    }
}
