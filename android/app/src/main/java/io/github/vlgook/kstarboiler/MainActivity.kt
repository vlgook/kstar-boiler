package io.github.vlgook.kstarboiler

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject

/** Один екран: стан, ручне керування, налаштування, журнал. Розмітка створюється в коді. */
class MainActivity : ComponentActivity() {
    private lateinit var p: Prefs
    private val h = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var roleSw: Switch
    private lateinit var permText: TextView
    private lateinit var stationText: TextView
    private lateinit var plugText: TextView
    private val edits = mutableMapOf<String, EditText>()
    private lateinit var hostSp: Spinner
    private lateinit var modeSp: Spinner

    private val ink by lazy { getColor(R.color.ink) }
    private val mute by lazy { getColor(R.color.mute) }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { refreshNow(); renderSettings() }
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { renderPerms() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        p = Prefs(this)
        Notify.channels(this)
        setContentView(build())
        renderSettings()
        if (Build.VERSION.SDK_INT >= 33 && !Notify.permitted(this)) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onResume() {
        super.onResume()
        renderPerms()
        refreshNow()
        h.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        h.removeCallbacks(ticker)
    }

    private val ticker = object : Runnable {
        override fun run() { render(); h.postDelayed(this, 5000) }
    }

    /** Керуючий телефон – цикл у сервісі; інший – лише читання стану для екрана. */
    private fun refreshNow() {
        if (p.controller) {
            ControlService.running?.tick() ?: ControlService.start(applicationContext)
        } else Thread { try { Engine.cycle(applicationContext, false) } catch (e: Exception) {}; runOnUiThread { render() } }.start()
    }

    // ---------------- розмітка ----------------

    private val pages = mutableListOf<ScrollView>()
    private val tabViews = mutableListOf<TextView>()

    private fun build(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }

        // шапка: назва, версія, автор (посилання на LinkedIn)
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(4)) }
        head.addView(TextView(this).apply { text = getString(R.string.app_name); textSize = 22f; setTypeface(null, Typeface.BOLD); setTextColor(ink) })
        head.addView(TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME} · © Володимир Гук"
            textSize = 13f; setTextColor(mute)
            setOnClickListener { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AUTHOR_URL))) } catch (e: Exception) {} }
        })
        root.addView(head)

        // вкладки
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(10), dp(6), dp(10), 0) }
        TABS.forEachIndexed { i, t ->
            val tv = TextView(this).apply {
                text = t; textSize = 14f; gravity = Gravity.CENTER
                setPadding(dp(4), dp(10), dp(4), dp(10))
                setOnClickListener { showTab(i) }
            }
            tabViews.add(tv)
            bar.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(bar)

        val frame = android.widget.FrameLayout(this)
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        val cols = TABS.map {
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(24)) }
            val sv = ScrollView(this).apply { addView(c) }
            pages.add(sv)
            frame.addView(sv, android.widget.FrameLayout.LayoutParams(-1, -1))
            c
        }
        val (colState, colRules, colConn, colLog) = cols
        var col = colState

        // стан
        card(col, "Стан").apply {
            status = text("…").apply { textSize = 15f; setLineSpacing(0f, 1.25f) }
            addView(status)
            addView(row(btn("Оновити") { refreshNow(); toast("Оновлюю…") }))
        }

        // ручне керування
        card(col, "Ручне керування").apply {
            addView(note("Має пріоритет над правилами на ${p.overrideH} год. Ручне «увімкнути» без мережі знімається при SoC ≤ ${p.floorSoc}%."))
            addView(row(btn("Увімкнути") { manual(true) }, btn("Вимкнути") { manual(false) }))
            addView(row(btn("Повернути автоматику") { manual(null) }))
        }

        // роль і дозволи
        card(col, "Автоматика").apply {
            roleSw = Switch(this@MainActivity).apply {
                text = "Цей телефон – керуючий"
                setTextColor(ink); textSize = 15f
                isChecked = p.controller
                setOnCheckedChangeListener { _, on ->
                    p.controller = on
                    if (on) { p.addLog("Автоматику ввімкнено на цьому телефоні"); ControlService.start(applicationContext) }
                    else { p.addLog("Автоматику вимкнено на цьому телефоні"); ControlService.stop(applicationContext) }
                    renderPerms()
                }
            }
            addView(roleSw)
            addView(note("Вмикайте лише на одному телефоні: тому, що постійно вдома в Wi-Fi і на зарядці. Інші телефони тільки показують стан і мають ручні кнопки."))
            permText = text("").apply { setPadding(0, dp(6), 0, dp(4)) }
            addView(permText)
            addView(row(btn("Точні будильники") { openExact() }, btn("Без обмежень батареї") { openBattery() }))
        }

        // KSTAR
        val kstarCol = colConn
        card(kstarCol, "KSTAR Sync").apply {
            stationText = text("")
            addView(stationText)
            addView(row(btn("Увійти / оновити вхід") { login.launch(Intent(this@MainActivity, LoginActivity::class.java)) }))
        }

        // правила
        col = colRules
        card(col, "Правила").apply {
            addView(edit("socOn", "Вмикати при SoC ≥, %", p.socOn))
            addView(edit("socOff", "Вимикати при SoC ≤ (мережа є), %", p.socOff))
            addView(edit("socOffUnsched", "Вимикати при SoC ≤ (аварійне відключення), %", p.socOffUnsched))
            addView(edit("pauseMin", "Мережа повернулася за графіком: не вмикати, хв", p.pauseMin))
            addView(edit("pauseUnschedMin", "Мережа повернулася поза графіком: не вмикати, хв", p.pauseUnschedMin))
            addView(edit("shortGridH", "Якщо за графіком мережа буде менше, год…", p.shortGridH))
            addView(edit("pauseShortMin", "…то після повернення за графіком не вмикати, хв", p.pauseShortMin))
            addView(edit("tolMin", "Допуск «за графіком», ± хв", p.tolMin))
            addView(edit("leadMin", "Без мережі вимикати до її появи за графіком, хв (0 – ні)", p.leadMin))
            addView(edit("overrideH", "Ручний режим триває, год", p.overrideH))
            addView(edit("floorSoc", "Ручне «увімкнути» знімати без мережі при SoC ≤, %", p.floorSoc))
            addView(edit("pollMin", "Перевіряти кожні, хв (2–5)", p.pollMin))
            addView(note("Між порогами бойлер лишається в попередньому стані: після паузи він чекає, доки АКБ дозарядиться до порога ввімкнення."))
            addView(label("Відключення за графіком"))
            addView(edit("capKwh", "Ємність АКБ, кВт·год", p.capKwh))
            addView(edit("reserveSoc", "Резерв АКБ, %", p.reserveSoc))
            addView(edit("boilerW", "Потужність ТЕНа, Вт", p.boilerW))
            addView(note("Без мережі за графіком поріг вимкнення рахується: резерв + заряд, який дому потрібен до кінця вікна (навантаження без бойлера × час, що лишився). Довге вікно – бойлер вимкнеться раніше, коротке – попрацює довше."))
        }

        // графік
        card(col, "Графік відключень").apply {
            addView(editS("gpvUrl", "Файл графіка (outage-data-ua)", p.gpvUrl))
            addView(editS("gpvGroup", "Черга", p.gpvGroup))
        }

        col.addView(row(btn("Зберегти налаштування") { save() }))

        // Tuya
        col = colConn
        card(col, "Хмара Tuya (iot.tuya.com)").apply {
            addView(label("Дата-центр"))
            hostSp = Spinner(this@MainActivity).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, TuyaCloud.HOSTS.map { it.second })
                setSelection(TuyaCloud.HOSTS.indexOfFirst { it.first == p.tuyaHost }.coerceAtLeast(0))
            }
            addView(hostSp)
            addView(editS("tuyaId", "Access ID / Client ID", p.tuyaId))
            addView(editS("tuyaSecret", "Access Secret / Client Secret", p.tuyaSecret, secret = true))
            addView(row(btn("Знайти розетки") { findDevices() }))
        }

        // розетка
        card(col, "Розетка").apply {
            plugText = text("")
            addView(plugText)
            addView(label("Канал керування"))
            modeSp = Spinner(this@MainActivity).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, MODES.map { it.second })
                setSelection(MODES.indexOfFirst { it.first == p.plugMode }.coerceAtLeast(0))
            }
            addView(modeSp)
            addView(editS("plugIp", "IP у домашній мережі (порожньо – шукати)", p.plugIp))
            addView(editS("plugVer", "Версія протоколу 3.3 / 3.4 / 3.5 (порожньо – авто)", p.plugVer))
            addView(editS("dp", "DP реле", p.dp))
            addView(editS("localKey", "local_key (заповнюється з хмари)", p.localKey, secret = true))
            addView(row(btn("Перевірити розетку") { diagnose() }))
            addView(note("Для локального керування закріпіть за розеткою постійну IP в роутері (DHCP reservation)."))
        }

        col.addView(row(btn("Зберегти налаштування") { save() }))

        card(colLog, "Журнал").apply {
            logView = text("").apply { textSize = 13f; setTextColor(mute) }
            addView(logView)
        }
        showTab(p.p.getInt("tab", 0))
        return root
    }

    private fun showTab(i: Int) {
        val k = i.coerceIn(0, TABS.size - 1)
        pages.forEachIndexed { j, v -> v.visibility = if (j == k) View.VISIBLE else View.GONE }
        tabViews.forEachIndexed { j, t ->
            val on = j == k
            t.setTextColor(if (on) ink else mute)
            t.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
            t.background = if (on) GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(getColor(R.color.card)) } else null
        }
        p.p.edit().putInt("tab", k).apply()
        if (k == 3) renderLog()
    }

    private fun card(parent: LinearLayout, title: String): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(getColor(R.color.card)) }
        }
        c.addView(TextView(this).apply { text = title; textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(mute); setPadding(0, 0, 0, dp(6)) })
        parent.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        return c
    }

    private fun text(s: String) = TextView(this).apply { text = s; textSize = 15f; setTextColor(ink) }
    private fun note(s: String) = TextView(this).apply { text = s; textSize = 13f; setTextColor(mute); setPadding(0, dp(2), 0, dp(6)) }
    private fun label(s: String) = TextView(this).apply { text = s; textSize = 12f; setTextColor(mute); setPadding(0, dp(8), 0, 0) }

    private fun btn(s: String, f: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; setOnClickListener { f() } }

    private fun row(vararg b: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        b.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) }) }
    }

    private fun edit(key: String, title: String, v: Int) = field(key, title, v.toString(), InputType.TYPE_CLASS_NUMBER)
    private fun editS(key: String, title: String, v: String, secret: Boolean = false) =
        field(key, title, v, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or (if (secret) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else 0))

    private fun field(key: String, title: String, v: String, type: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(title))
        val e = EditText(this@MainActivity).apply { setText(v); inputType = type; textSize = 15f; setTextColor(ink); isSingleLine = true }
        edits[key] = e
        addView(e)
    }

    // ---------------- дії ----------------

    private fun manual(on: Boolean?) {
        Thread {
            Engine.manual(applicationContext, on, p.overrideH)
            runOnUiThread { toast(when (on) { true -> "Увімкнено вручну"; false -> "Вимкнено вручну"; null -> "Автоматику повернуто" }); refreshNow() }
        }.start()
    }

    private fun num(key: String, min: Int, max: Int): Int? {
        val v = edits[key]?.text?.toString()?.trim()?.toIntOrNull()
        return if (v == null || v < min || v > max) null else v
    }

    private fun save() {
        val socOn = num("socOn", 5, 100); val socOff = num("socOff", 0, 95)
        val pause = num("pauseMin", 0, 180); val lead = num("leadMin", 0, 120)
        val ov = num("overrideH", 1, 24); val floor = num("floorSoc", 0, 90); val poll = num("pollMin", 2, 5)
        if (socOn == null || socOff == null || socOff >= socOn) return toast("Пороги SoC: вимкнення має бути нижчим за ввімкнення")
        if (pause == null || lead == null || ov == null || floor == null || poll == null) return toast("Перевірте числові поля (опитування 2–5 хв)")
        val offU = num("socOffUnsched", 0, 95); val pauseU = num("pauseUnschedMin", 0, 240); val tol = num("tolMin", 0, 120)
        val cap = num("capKwh", 1, 500); val res = num("reserveSoc", 0, 90); val bw = num("boilerW", 100, 10000)
        if (offU == null || offU >= socOn) return toast("Поріг аварійного відключення має бути нижчим за поріг ввімкнення")
        if (pauseU == null || tol == null || cap == null || res == null || bw == null) return toast("Перевірте числові поля")
        if (res >= socOn - 5) return toast("Резерв АКБ має бути щонайменше на 5% нижчим за поріг ввімкнення")
        val sg = num("shortGridH", 0, 24); val ps = num("pauseShortMin", 0, 240)
        if (sg == null || ps == null) return toast("Перевірте числові поля короткого проміжку мережі")
        p.shortGridH = sg; p.pauseShortMin = ps
        p.socOffUnsched = offU; p.pauseUnschedMin = pauseU; p.tolMin = tol; p.capKwh = cap; p.reserveSoc = res; p.boilerW = bw
        val ver = edits["plugVer"]!!.text.toString().trim()
        if (ver.isNotEmpty() && ver !in listOf("3.3", "3.4", "3.5")) return toast("Версія протоколу: 3.3, 3.4 або 3.5")
        val key = edits["localKey"]!!.text.toString().trim()
        if (key.isNotEmpty() && key.toByteArray().size != 16) return toast("local_key має бути 16 символів")
        p.socOn = socOn; p.socOff = socOff; p.pauseMin = pause; p.leadMin = lead
        p.overrideH = ov; p.floorSoc = floor; p.pollMin = poll
        p.gpvUrl = edits["gpvUrl"]!!.text.toString().ifBlank { Prefs.DEFAULT_GPV_URL }
        p.gpvGroup = edits["gpvGroup"]!!.text.toString().ifBlank { "GPV4.1" }
        val host = TuyaCloud.HOSTS[hostSp.selectedItemPosition].first
        val id = edits["tuyaId"]!!.text.toString(); val sec = edits["tuyaSecret"]!!.text.toString()
        if (host != p.tuyaHost || id.trim() != p.tuyaId || sec.trim() != p.tuyaSecret) { p.cloudToken = ""; p.cloudTokenExp = 0 }
        p.tuyaHost = host; p.tuyaId = id; p.tuyaSecret = sec
        p.plugMode = MODES[modeSp.selectedItemPosition].first
        p.plugIp = edits["plugIp"]!!.text.toString(); p.plugVer = ver
        p.dp = edits["dp"]!!.text.toString().ifBlank { "1" }
        p.localKey = key
        p.p.edit().putLong("localFailAt", 0).apply()
        p.addLog("Налаштування збережено")
        toast("Збережено")
        refreshNow()
    }

    /** Список пристроїв із хмари: вибрана розетка дає ID і local_key. */
    private fun findDevices() {
        save()
        Thread {
            try {
                val list = TuyaCloud(p).devices()
                runOnUiThread {
                    if (list.isEmpty()) toast("У проєкті немає пристроїв. Прив'яжіть акаунт Smart Life: Devices → Link App Account")
                    else AlertDialog.Builder(this).setTitle("Розетка бойлера")
                        .setItems(list.map { "${it.name}" + (if (it.online) "" else " (офлайн)") + "\n${it.product}" }.toTypedArray()) { _, i ->
                            val d = list[i]
                            p.devId = d.id; p.devName = d.name; p.localKey = d.localKey
                            p.p.edit().remove("autoIp").remove("autoVer").putLong("localFailAt", 0).apply()
                            edits["localKey"]?.setText(d.localKey)
                            p.addLog("Вибрано розетку ${d.name}")
                            renderSettings(); refreshNow()
                        }.show()
                }
            } catch (e: Exception) { runOnUiThread { alert("Хмара Tuya", e.message ?: e.toString()) } }
        }.start()
    }

    /** Перевірка обох каналів окремо: що бачить телефон локально і що каже хмара. */
    private fun diagnose() {
        toast("Перевіряю, до 15 с…")
        Thread {
            val sb = StringBuilder()
            if (p.devId.isEmpty()) sb.append("Розетку не вибрано: «Знайти розетки».\n")
            else {
                sb.append("ID: ${p.devId}\n\n")
                if (p.localKey.length == 16) {
                    try {
                        val f = Plug.discover(applicationContext, p.devId)
                        sb.append(if (f != null) "Оголошення в мережі: ${f.ip}, протокол ${f.version}\n" else "Оголошень розетки не почуто (інша мережа або вимкнений broadcast)\n")
                        val ip = p.plugIp.ifEmpty { f?.ip ?: "" }
                        val ver = p.plugVer.ifEmpty { f?.version ?: "" }
                        if (ip.isNotEmpty() && ver.isNotEmpty()) {
                            val v = TuyaLocal(p.devId, p.localKey, ip, ver, p.dp.ifEmpty { "1" }).status()
                            sb.append("Локально ($ip, $ver): ${if (v == null) "стан не отримано" else if (v) "увімкнено" else "вимкнено"}\n")
                            p.p.edit().putString("autoIp", f?.ip ?: ip).putString("autoVer", f?.version ?: ver).putLong("localFailAt", 0).apply()
                        }
                    } catch (e: Exception) { sb.append("Локально: ${e.message ?: e.javaClass.simpleName}\n") }
                } else sb.append("Локально: немає local_key\n")
                val c = TuyaCloud(p)
                if (c.configured) try {
                    val s = c.status(p.devId)
                    sb.append("Хмара: ${if (s.on == null) "немає перемикача" else if (s.on) "увімкнено" else "вимкнено"} (код ${s.code}" +
                        (s.powerW?.let { ", ${it.toInt()} Вт" } ?: "") + ")\n")
                } catch (e: Exception) { sb.append("Хмара: ${e.message}\n") }
                else sb.append("Хмара: не налаштовано\n")
            }
            runOnUiThread { alert("Перевірка розетки", sb.toString()) }
        }.start()
    }

    private fun openExact() {
        if (Build.VERSION.SDK_INT >= 31) try {
            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        } catch (e: Exception) { toast("Відкрийте налаштування застосунку вручну") }
        else toast("На цій версії Android дозвіл не потрібен")
    }

    @android.annotation.SuppressLint("BatteryLife")
    private fun openBattery() {
        try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        catch (e: Exception) { try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e2: Exception) {} }
    }

    // ---------------- відображення ----------------

    private fun renderPerms() {
        if (!::permText.isInitialized) return
        val exact = ControlService.canExact(this)
        val batt = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        permText.text = "Точні будильники: ${if (exact) "дозволено" else "ні – перевірка може запізнюватися"}\n" +
            "Обмеження батареї: ${if (batt) "вимкнено" else "діють – Android може пригальмовувати автоматику"}\n" +
            "Сповіщення: ${if (Notify.permitted(this)) "дозволено" else "заборонено"}"
        permText.setTextColor(if (exact && batt) mute else getColor(R.color.warn))
    }

    private fun renderSettings() {
        stationText.text = if (p.token.isEmpty()) "Вхід не виконано" else "Станція: ${p.stationName.ifEmpty { p.sid }}"
        plugText.text = if (p.devId.isEmpty()) "Розетку не вибрано" else "${p.devName.ifEmpty { "Розетка" }} · ${p.devId}"
    }

    private fun render() {
        val s = p.snap
        val L = mutableListOf<String>()
        if (!p.controller) L.add("⚠ Автоматика на цьому телефоні вимкнена – лише перегляд")
        if (s.length() == 0) { status.text = "Ще немає даних"; renderLog(); return }
        val ks = s.optString("ksErr")
        L.add(if (s.has("soc")) "Станція: SoC ${s.optDouble("soc").toInt()}% · " + (if (s.optBoolean("island")) "без мережі" else "мережа є") +
                (if (s.optLong("tData") > 0) " · дані ${Engine.hm(s.optLong("tData"))}" else "") else "Станція: —")
        if (ks.isNotEmpty()) L.add("   $ks")
        val plug = when { !s.has("plugOn") -> "невідомо"; s.optBoolean("plugOn") -> "увімкнено"; else -> "вимкнено" }
        val via = when (s.optString("via")) { "local" -> " (локально)"; "cloud" -> " (хмара)"; else -> "" }
        L.add("Бойлер: $plug$via" + (if (s.has("powerW")) " · ${s.optDouble("powerW").toInt()} Вт" else ""))
        s.optString("plugErr").takeIf { it.isNotEmpty() }?.let { L.add("   $it") }
        L.add("Рішення: ${s.optString("reason", "—")}")
        if (s.has("ovOn")) L.add("Ручний режим до ${Engine.hm(s.optLong("ovUntil"))}")
        L.add(when {
            s.has("curA") -> "Графік: відключення зараз, до ${Engine.hm(s.optLong("curB"))}"
            s.has("nextA") -> "Графік: наступне ${day(s.optLong("nextA"))}${Engine.hm(s.optLong("nextA"))}–${Engine.hm(s.optLong("nextB"))}"
            else -> "Графік: відключень не заплановано"
        })
        L.add("Оновлено ${Engine.hm(s.optLong("at"))}" + (if (p.controller && s.has("wake")) " · наступна перевірка ${Engine.hm(s.optLong("wake"))}" else ""))
        status.text = L.joinToString("\n")
        renderLog()
    }

    private fun day(ms: Long): String {
        val z = Kstar.zone("Europe/Kiev")
        val d = java.time.Instant.ofEpochMilli(ms).atZone(z).toLocalDate()
        val today = java.time.LocalDate.now(z)
        return when (d) { today -> ""; today.plusDays(1) -> "завтра "; else -> "%02d.%02d ".format(d.dayOfMonth, d.monthValue) }
    }

    private fun renderLog() {
        val l = p.log()
        val sb = StringBuilder()
        for (k in l.length() - 1 downTo maxOf(0, l.length() - 30)) {
            val e = l.optJSONObject(k) ?: JSONObject()
            val at = e.optLong("at")
            sb.append(day(at)).append(Engine.hm(at)).append("  ").append(e.optString("t")).append('\n')
        }
        logView.text = sb.toString().ifEmpty { "Подій ще немає" }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun alert(t: String, m: String) = AlertDialog.Builder(this).setTitle(t).setMessage(m).setPositiveButton("OK", null).show()

    companion object {
        val TABS = listOf("Стан", "Правила", "Підключення", "Журнал")
        const val AUTHOR_URL = "https://www.linkedin.com/in/vladimirguk/"
        val MODES = listOf("auto" to "Локально, резерв – хмара", "local" to "Лише локально", "cloud" to "Лише хмара")
    }
}
