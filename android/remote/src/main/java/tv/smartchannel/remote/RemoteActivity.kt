package tv.smartchannel.remote

import android.app.Activity
import android.graphics.Color
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Finds the Smart Channel box on the home Wi-Fi and shows its app full screen. */
class RemoteActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("remote", MODE_PRIVATE) }
    private var web: WebView? = null
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(10, 1, 36); window.navigationBarColor = Color.rgb(7, 1, 26)
        showSetup("Looking for your TV box…")
        thread { connect() }
    }

    private fun isBox(host: String, timeout: Int = 1500): Boolean = runCatching {
        val c = URL("http://$host/api/settings").openConnection() as HttpURLConnection
        c.connectTimeout = timeout; c.readTimeout = timeout
        c.responseCode == 200 && c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.contains("tmdb_set")
    }.getOrDefault(false)

    private fun connect() {
        val saved = prefs.getString("box", null)
        if (saved != null && isBox(saved)) { main.post { open(saved) }; return }
        main.post { status.text = "Searching the Wi-Fi for your TV box…" }
        val found = scan()
        main.post {
            if (found != null) { prefs.edit().putString("box", found).apply(); open(found) }
            else status.text = "Couldn't find the TV box. Make sure the phone is on the home Wi-Fi and the box is on, or type its address."
        }
    }

    /** Try every address on this phone's Wi-Fi network for the Smart Channel app (port 8765). */
    private fun scan(): String? {
        val cm = getSystemService(ConnectivityManager::class.java)
        val ip = cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address }?.hostAddress
            ?: return null
        val prefix = ip.substringBeforeLast('.')
        val hit = AtomicReference<String?>(null)
        val pool = Executors.newFixedThreadPool(32)
        for (i in 1..254) pool.execute { val h = "$prefix.$i:8765"; if (hit.get() == null && isBox(h, 700)) hit.compareAndSet(null, h) }
        pool.shutdown(); pool.awaitTermination(20, TimeUnit.SECONDS)
        return hit.get()
    }

    private fun showSetup(msg: String) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(60, 60, 60, 60); setBackgroundColor(Color.rgb(10, 1, 36)) }
        col.addView(TextView(this).apply { text = "Smart Channel"; textSize = 30f; setTextColor(Color.rgb(255, 95, 162)); gravity = Gravity.CENTER })
        status = TextView(this).apply { text = msg; textSize = 16f; setTextColor(Color.rgb(220, 210, 245)); gravity = Gravity.CENTER; setPadding(0, 30, 0, 30) }
        col.addView(status)
        val input = EditText(this).apply { hint = "Box address, e.g. 192.168.1.50"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        col.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(Button(this).apply { text = "Connect"; setOnClickListener {
            val a = input.text.toString().trim().removePrefix("http://").trimEnd('/').let { if (':' in it) it else "$it:8765" }
            status.text = "Connecting to $a…"
            thread { val ok = isBox(a); main.post { if (ok) { prefs.edit().putString("box", a).apply(); open(a) } else status.text = "No Smart Channel box at $a." } }
        } })
        col.addView(Button(this).apply { text = "Search again"; setOnClickListener { status.text = "Searching…"; thread { connect() } } })
        setContentView(col)
    }

    private fun open(host: String) {
        val w = WebView(this).apply {
            setBackgroundColor(Color.rgb(7, 1, 26))
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onReceivedError(v: WebView, req: WebResourceRequest, err: WebResourceError) {
                    if (req.isForMainFrame) showSetup("Lost the TV box. Is it on?")
                }
            }
            loadUrl("http://$host/")
        }
        web = w
        setContentView(w)
    }

    @Deprecated("Back closes the app")
    override fun onBackPressed() { if (web?.canGoBack() == true) web?.goBack() else super.onBackPressed() }
}
