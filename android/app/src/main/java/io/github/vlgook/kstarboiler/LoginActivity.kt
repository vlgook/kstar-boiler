package io.github.vlgook.kstarboiler

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray

/**
 * Вхід у KSTAR Sync: звичайна сторінка порталу у WebView. Після входу токен береться з localStorage
 * (kstar-account-storage → state.accessToken), як у kstar-status, і вибирається станція.
 */
class LoginActivity : ComponentActivity() {
    private lateinit var web: WebView
    private val h = Handler(Looper.getMainLooper())
    private var done = false
    private val bad = mutableSetOf<String>() // токени, які портал уже відхилив

    private val js = "(function(){try{return JSON.parse(localStorage.getItem('kstar-account-storage')).state.accessToken||''}catch(e){return ''}})()"

    private val poll = object : Runnable {
        override fun run() {
            if (done || isFinishing || isDestroyed) return
            web.evaluateJavascript(js) { r ->
                val tok = try { JSONArray("[$r]").optString(0) } catch (e: Exception) { "" }
                if (tok.isNotEmpty() && tok != "null" && tok !in bad && !done) onToken(tok)
            }
            h.postDelayed(this, 1500)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        web = WebView(this)
        val root = FrameLayout(this)
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        CookieManager.getInstance().setAcceptCookie(true)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: android.webkit.WebResourceRequest): Boolean {
                val scheme = req.url.scheme ?: ""
                val host = req.url.host ?: ""
                return !(scheme == "https" && (host == "ksdatacloud.com" || host.endsWith(".ksdatacloud.com")))
            }
        }
        web.loadUrl("https://sync.ksdatacloud.com/")
        Toast.makeText(this, "Увійдіть у KSTAR Sync – вікно закриється саме", Toast.LENGTH_LONG).show()
        h.postDelayed(poll, 2000)
    }

    private fun onToken(tok: String) {
        done = true
        val p = Prefs(this)
        Thread {
            try {
                val api = Kstar(tok)
                val list = api.stations()
                if (list.isEmpty()) throw Exception("У акаунті немає станцій")
                p.token = tok
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (list.size == 1 || list.any { it.sid == p.sid }) pick(api, list.firstOrNull { it.sid == p.sid } ?: list[0])
                    else AlertDialog.Builder(this).setTitle("Станція")
                        .setItems(list.map { it.name }.toTypedArray()) { _, i -> pick(api, list[i]) }
                        .setCancelable(false).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    bad.add(tok)
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (e !is Kstar.AuthException) Toast.makeText(this, "KSTAR: ${e.message}", Toast.LENGTH_LONG).show()
                    done = false
                    h.postDelayed(poll, 3000)
                }
            }
        }.start()
    }

    private fun pick(api: Kstar, st: Kstar.Station) {
        Thread {
            try {
                val i = api.info(st.sid)
                val p = Prefs(this)
                p.sid = i.sid; p.cid = i.cid; p.tz = i.tz; p.stationName = i.name.ifEmpty { st.name }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(this, "Станція: ${p.stationName}", Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK)
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(this, "KSTAR: ${e.message}", Toast.LENGTH_LONG).show()
                    done = false
                    h.postDelayed(poll, 3000)
                }
            }
        }.start()
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        web.destroy()
        super.onDestroy()
    }
}
