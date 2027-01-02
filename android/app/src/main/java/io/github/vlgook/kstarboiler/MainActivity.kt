package io.github.vlgook.kstarboiler

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.R as M
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONObject

/**
 * Один екран у стилі Material You: чотири сторінки й нижня панель навігації.
 * Кольори – зі шпалер (Android 12+), розмітка створюється в коді.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var p: Prefs
    private val h = Handler(Looper.getMainLooper())

    // стан
    private lateinit var heroCard: MaterialCardView
    private lateinit var socBig: TextView
    private lateinit var gridLine: TextView
    private lateinit var boilerLine: TextView
    private lateinit var reasonLine: TextView
    private lateinit var details: TextView
    private lateinit var warnLine: TextView
    private lateinit var manualNote: TextView
    // інше
    private lateinit var logView: TextView
    private lateinit var roleSw: MaterialSwitch
    private lateinit var permText: TextView
    private lateinit var stationText: TextView
    private lateinit var plugText: TextView
    private lateinit var nav: BottomNavigationView
    private val edits = mutableMapOf<String, EditText>()
    private var hostIdx = 0
    private var modeIdx = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun color(attr: Int) = MaterialColors.getColor(this, attr, 0)

    private val login = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { refreshNow(); renderSettings() }
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { renderPerms() }
    private val backupOut = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) Thread {
            val msg = try { "Бекап збережено: ${Backup.export(applicationContext, uri)} налаштувань" } catch (e: Exception) { "Бекап не збережено: ${e.message}" }
            runOnUiThread { if (!isFinishing && !isDestroyed) toast(msg) }
        }.start()
    }
    private val backupIn = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) MaterialAlertDialogBuilder(this)
            .setTitle("Відновити налаштування?")
            .setMessage("Поточні правила, ключі Tuya й розетку буде замінено даними з файлу. Після відновлення увійдіть у KSTAR Sync і, якщо це керуючий телефон, увімкніть «Цей телефон – керуючий».")
            .setNegativeButton("Скасувати", null)
            .setPositiveButton("Відновити") { _, _ ->
                Thread {
                    try {
                        val n = Backup.restore(applicationContext, uri)
                        runOnUiThread { if (!isFinishing && !isDestroyed) { toast("Відновлено $n налаштувань"); recreate() } }
                    } catch (e: Exception) { runOnUiThread { alert("Відновлення", e.message ?: e.toString()) } }
                }.start()
            }.show()
    }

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
        } else Thread { try { Engine.cycle(applicationContext, false) } catch (e: Exception) {}; runOnUiThread { if (!isFinishing && !isDestroyed) render() } }.start()
    }

    // ---------------- розмітка ----------------

    private val pages = mutableListOf<ScrollView>()

    private fun build(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(M.attr.colorSurface))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, ime.bottom)
            nav.visibility = if (ime.bottom > 0) View.GONE else View.VISIBLE
            insets // нижню панель (відступ під навігацію Android) відсуває сама BottomNavigationView
        }

        // шапка: назва, версія й автор (торкання відкриває LinkedIn)
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), dp(6)) }
        head.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextAppearance(M.style.TextAppearance_Material3_HeadlineSmall)
            setTextColor(color(M.attr.colorOnSurface))
        })
        head.addView(TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME} · © Володимир Гук"
            setTextAppearance(M.style.TextAppearance_Material3_BodySmall)
            setTextColor(color(M.attr.colorOnSurfaceVariant))
            setOnClickListener { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AUTHOR_URL))) } catch (e: Exception) {} }
        })
        root.addView(head)

        val frame = FrameLayout(this)
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        val cols = TABS.map {
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(24)) }
            val sv = ScrollView(this).apply { addView(c); isFillViewport = true; clipToPadding = false }
            pages.add(sv)
            frame.addView(sv, FrameLayout.LayoutParams(-1, -1))
            c
        }
        val (colState, colRules, colConn, colLog) = cols

        nav = BottomNavigationView(this).apply {
            labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
            TABS.forEachIndexed { i, t -> menu.add(Menu.NONE, i, i, t).setIcon(TAB_ICONS[i]) }
            setOnItemSelectedListener { showTab(it.itemId); true }
        }
        root.addView(nav, LinearLayout.LayoutParams(-1, -2))

        // ===== Стан =====
        heroCard = card(colState, null, M.attr.colorPrimaryContainer)
        heroCard.content().apply {
            socBig = TextView(this@MainActivity).apply { setTextAppearance(M.style.TextAppearance_Material3_DisplayMedium) }
            gridLine = TextView(this@MainActivity).apply { setTextAppearance(M.style.TextAppearance_Material3_TitleMedium) }
            boilerLine = TextView(this@MainActivity).apply { setTextAppearance(M.style.TextAppearance_Material3_HeadlineSmall); setPadding(0, dp(14), 0, dp(2)) }
            reasonLine = TextView(this@MainActivity).apply { setTextAppearance(M.style.TextAppearance_Material3_BodyMedium) }
            addView(socBig); addView(gridLine); addView(boilerLine); addView(reasonLine)
        }
        card(colState, "Деталі").content().apply {
            warnLine = text("").apply { setTextColor(color(androidx.appcompat.R.attr.colorError)); visibility = View.GONE; setPadding(0, 0, 0, dp(6)) }
            details = text("…").apply { setLineSpacing(0f, 1.2f) }
            addView(warnLine); addView(details)
            addView(row(tonal("Оновити") { refreshNow(); toast("Оновлюю…") }))
        }
        card(colState, "Ручне керування").content().apply {
            manualNote = note("")
            addView(manualNote)
            addView(row(filled("Увімкнути") { manual(true) }, tonal("Вимкнути") { manual(false) }))
            addView(row(outlined("Повернути автоматику") { manual(null) }))
        }
        card(colState, "Автоматика").content().apply {
            roleSw = MaterialSwitch(this@MainActivity).apply {
                text = "Цей телефон – керуючий"
                setTextAppearance(M.style.TextAppearance_Material3_BodyLarge)
                setTextColor(color(M.attr.colorOnSurface))
                isChecked = p.controller
                setOnCheckedChangeListener { _, on ->
                    p.controller = on
                    if (on) { p.addLog("Автоматику ввімкнено на цьому телефоні"); ControlService.start(applicationContext) }
                    else { p.addLog("Автоматику вимкнено на цьому телефоні"); ControlService.stop(applicationContext) }
                    renderPerms()
                }
            }
            addView(roleSw, LinearLayout.LayoutParams(-1, -2))
            addView(note("Вмикайте лише на одному телефоні: тому, що постійно вдома в Wi-Fi і на зарядці. Інші телефони показують стан і мають ручні кнопки."))
            permText = text("").apply { setPadding(0, dp(6), 0, dp(4)) }
            addView(permText)
            addView(row(tonal("Точні будильники") { openExact() }, tonal("Без обмежень батареї") { openBattery() }))
        }

        // ===== Правила =====
        card(colRules, "Пороги заряду").content().apply {
            addView(edit("socOn", "Вмикати при SoC ≥, %", p.socOn))
            addView(edit("socOff", "Вимикати при SoC ≤ (мережа є), %", p.socOff))
            addView(edit("socOffUnsched", "Вимикати при SoC ≤ (аварійне відключення), %", p.socOffUnsched))
            addView(note("Між порогами бойлер лишається в попередньому стані: після паузи він чекає, доки АКБ дозарядиться до порога ввімкнення."))
        }
        card(colRules, "Поява мережі").content().apply {
            addView(edit("pauseMin", "За графіком: не вмикати, хв", p.pauseMin))
            addView(edit("pauseUnschedMin", "Поза графіком: не вмикати, хв", p.pauseUnschedMin))
            addView(edit("shortGridH", "Якщо за графіком мережа буде менше, год…", p.shortGridH))
            addView(edit("pauseShortMin", "…то після повернення не вмикати, хв", p.pauseShortMin))
            addView(edit("tolMin", "Допуск «за графіком», ± хв", p.tolMin))
            addView(edit("leadMin", "Без мережі вимикати до її появи, хв (0 – ні)", p.leadMin))
        }
        card(colRules, "Відключення за графіком").content().apply {
            addView(edit("capKwh", "Ємність АКБ, кВт·год", p.capKwh))
            addView(edit("reserveSoc", "Резерв АКБ, %", p.reserveSoc))
            addView(edit("boilerW", "Потужність ТЕНа, Вт", p.boilerW))
            addView(note("Поріг вимкнення = резерв + заряд, потрібний дому до кінця вікна (навантаження без бойлера × час, що лишився). Довге вікно – бойлер вимкнеться раніше, коротке – попрацює довше."))
        }
        card(colRules, "Ручний режим і перевірки").content().apply {
            addView(edit("overrideH", "Ручний режим триває, год", p.overrideH))
            addView(edit("floorSoc", "Ручне «увімкнути» знімати без мережі при SoC ≤, %", p.floorSoc))
            addView(edit("pollMin", "Перевіряти кожні, хв (2–5)", p.pollMin))
        }
        card(colRules, "Графік відключень").content().apply {
            addView(editS("gpvUrl", "Файл графіка (outage-data-ua)", p.gpvUrl))
            addView(editS("gpvGroup", "Черга", p.gpvGroup))
        }
        colRules.addView(row(filled("Зберегти налаштування") { save() }))

        // ===== Підключення =====
        card(colConn, "KSTAR Sync").content().apply {
            stationText = text("")
            addView(stationText)
            addView(row(tonal("Увійти / оновити вхід") { login.launch(Intent(this@MainActivity, LoginActivity::class.java)) }))
        }
        card(colConn, "Хмара Tuya (iot.tuya.com)").content().apply {
            hostIdx = TuyaCloud.HOSTS.indexOfFirst { it.first == p.tuyaHost }.coerceAtLeast(0)
            addView(dropdown("Дата-центр", TuyaCloud.HOSTS.map { it.second }, hostIdx) { hostIdx = it })
            addView(editS("tuyaId", "Access ID / Client ID", p.tuyaId))
            addView(editS("tuyaSecret", "Access Secret / Client Secret", p.tuyaSecret, secret = true))
            addView(row(tonal("Знайти розетки") { findDevices() }))
        }
        card(colConn, "Розетка").content().apply {
            plugText = text("")
            addView(plugText)
            modeIdx = MODES.indexOfFirst { it.first == p.plugMode }.coerceAtLeast(0)
            addView(dropdown("Канал керування", MODES.map { it.second }, modeIdx) { modeIdx = it })
            addView(editS("plugIp", "IP розетки (порожньо: авто)", p.plugIp))
            addView(editS("plugVer", "Протокол 3.3/3.4/3.5 (порожньо: авто)", p.plugVer))
            addView(editS("dp", "DP реле", p.dp))
            addView(editS("localKey", "local_key (заповнюється з хмари)", p.localKey, secret = true))
            addView(row(tonal("Перевірити розетку") { diagnose() }))
            addView(note("Для локального керування закріпіть за розеткою постійну IP в роутері (DHCP reservation)."))
        }
        colConn.addView(row(filled("Зберегти налаштування") { save() }))
        card(colConn, "Бекап налаштувань").content().apply {
            addView(note("Файл JSON з правилами, Access ID Tuya, розеткою й станцією. Access Secret, local_key і вхід у KSTAR Sync у файл не потрапляють: після відновлення введіть Secret, натисніть «Знайти розетки» й увійдіть у KSTAR Sync."))
            addView(row(tonal("Зберегти в файл") {
                backupOut.launch("kstar-boiler-backup-${java.time.LocalDate.now()}.json")
            }, tonal("Відновити з файлу") {
                backupIn.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*"))
            }))
        }

        // ===== Журнал =====
        card(colLog, "Останні події").content().apply {
            logView = text("").apply { setTextAppearance(M.style.TextAppearance_Material3_BodyMedium); setTextColor(color(M.attr.colorOnSurfaceVariant)); setLineSpacing(0f, 1.25f) }
            addView(logView)
        }

        val tab = p.p.getInt("tab", 0).coerceIn(0, TABS.size - 1)
        nav.selectedItemId = tab
        showTab(tab)
        return root
    }

    private fun showTab(i: Int) {
        val k = i.coerceIn(0, TABS.size - 1)
        pages.forEachIndexed { j, v -> v.visibility = if (j == k) View.VISIBLE else View.GONE }
        p.p.edit().putInt("tab", k).apply()
        if (k == 3) renderLog()
    }

    // ---------------- компоненти Material 3 ----------------

    /** Картка з заголовком; [bgAttr] – роль кольору тла. */
    private fun card(parent: LinearLayout, title: String?, bgAttr: Int = M.attr.colorSurfaceContainer): MaterialCardView {
        val c = MaterialCardView(this).apply {
            radius = dp(24).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(color(bgAttr))
        }
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(16)) }
        if (title != null) inner.addView(TextView(this).apply {
            text = title
            setTextAppearance(M.style.TextAppearance_Material3_TitleMedium)
            setTextColor(color(M.attr.colorOnSurface))
            setPadding(0, 0, 0, dp(8))
        })
        c.addView(inner)
        parent.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        return c
    }

    private fun MaterialCardView.content() = getChildAt(0) as LinearLayout

    private fun text(s: String) = TextView(this).apply {
        text = s
        setTextAppearance(M.style.TextAppearance_Material3_BodyLarge)
        setTextColor(color(M.attr.colorOnSurface))
    }

    private fun note(s: String) = TextView(this).apply {
        text = s
        setTextAppearance(M.style.TextAppearance_Material3_BodyMedium)
        setTextColor(color(M.attr.colorOnSurfaceVariant))
        setPadding(0, dp(4), 0, dp(8))
    }

    private fun filled(s: String, f: () -> Unit) = MaterialButton(this).apply { text = s; setOnClickListener { f() } }
    private fun tonal(s: String, f: () -> Unit) = MaterialButton(this, null, R.attr.tonalButtonStyle).apply { text = s; setOnClickListener { f() } }
    private fun outlined(s: String, f: () -> Unit) = MaterialButton(this, null, M.attr.materialButtonOutlinedStyle).apply { text = s; setOnClickListener { f() } }

    private fun row(vararg b: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, 0)
        b.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i < b.size - 1) marginEnd = dp(8) }) }
    }

    private fun edit(key: String, title: String, v: Int) = field(key, title, v.toString(), InputType.TYPE_CLASS_NUMBER)
    private fun editS(key: String, title: String, v: String, secret: Boolean = false) =
        field(key, title, v, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0), secret)

    /** Поле з підписом, що «спливає» над текстом (TextInputLayout, контурний стиль). */
    private fun field(key: String, title: String, v: String, type: Int, passwordToggle: Boolean = false): TextInputLayout {
        val til = TextInputLayout(this).apply { hint = title }
        val e = TextInputEditText(til.context).apply { isSingleLine = true; inputType = type; setText(v) }
        til.addView(e)
        if (passwordToggle) til.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        edits[key] = e
        til.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        return til
    }

    /** Випадний список Material 3 (exposed dropdown). */
    private fun dropdown(title: String, items: List<String>, selected: Int, onPick: (Int) -> Unit): TextInputLayout {
        val til = TextInputLayout(this, null, R.attr.dropdownStyle).apply { hint = title }
        val ac = MaterialAutoCompleteTextView(til.context).apply {
            inputType = InputType.TYPE_NULL
            setSimpleItems(items.toTypedArray())
            setText(items[selected], false)
            setOnItemClickListener { _, _, pos, _ -> onPick(pos) }
        }
        til.addView(ac)
        til.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        return til
    }

    // ---------------- дії ----------------

    private fun manual(on: Boolean?) {
        Thread {
            Engine.manual(applicationContext, on, p.overrideH)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                render()
                toast(when (on) { true -> "Увімкнено вручну"; false -> "Вимкнено вручну"; null -> "Автоматику повернуто" })
                refreshNow()
            }
        }.start()
    }

    private fun num(key: String, min: Int, max: Int): Int? {
        val v = edits[key]?.text?.toString()?.trim()?.toIntOrNull()
        return if (v == null || v < min || v > max) null else v
    }

    private fun failSave(msg: String): Boolean {
        toast(msg)
        return false
    }

    private fun save(): Boolean {
        val socOn = num("socOn", 5, 100); val socOff = num("socOff", 0, 95)
        val pause = num("pauseMin", 0, 180); val lead = num("leadMin", 0, 120)
        val ov = num("overrideH", 1, 24); val floor = num("floorSoc", 0, 90); val poll = num("pollMin", 2, 5)
        if (socOn == null || socOff == null || socOff >= socOn) return failSave("Пороги SoC: вимкнення має бути нижчим за ввімкнення")
        if (pause == null || lead == null || ov == null || floor == null || poll == null) return failSave("Перевірте числові поля (опитування 2–5 хв)")
        val offU = num("socOffUnsched", 0, 95); val pauseU = num("pauseUnschedMin", 0, 240); val tol = num("tolMin", 0, 120)
        val cap = num("capKwh", 1, 500); val res = num("reserveSoc", 0, 90); val bw = num("boilerW", 100, 10000)
        if (offU == null || offU >= socOn) return failSave("Поріг аварійного відключення має бути нижчим за поріг ввімкнення")
        if (pauseU == null || tol == null || cap == null || res == null || bw == null) return failSave("Перевірте числові поля")
        if (res >= socOn - 5) return failSave("Резерв АКБ має бути щонайменше на 5% нижчим за поріг ввімкнення")
        val sg = num("shortGridH", 0, 24); val ps = num("pauseShortMin", 0, 240)
        if (sg == null || ps == null) return failSave("Перевірте числові поля короткого проміжку мережі")
        val gpvUrl = edits["gpvUrl"]!!.text.toString().trim().ifBlank { Prefs.DEFAULT_GPV_URL }
        if (!gpvUrl.startsWith("https://")) return failSave("Файл графіка має починатися з https://")
        val ver = edits["plugVer"]!!.text.toString().trim()
        if (ver.isNotEmpty() && ver !in listOf("3.3", "3.4", "3.5")) return failSave("Версія протоколу: 3.3, 3.4 або 3.5")
        val key = edits["localKey"]!!.text.toString().trim()
        if (key.isNotEmpty() && key.toByteArray(Charsets.UTF_8).size != 16) return failSave("local_key має бути 16 символів")

        p.shortGridH = sg; p.pauseShortMin = ps
        p.socOffUnsched = offU; p.pauseUnschedMin = pauseU; p.tolMin = tol; p.capKwh = cap; p.reserveSoc = res; p.boilerW = bw
        p.socOn = socOn; p.socOff = socOff; p.pauseMin = pause; p.leadMin = lead
        p.overrideH = ov; p.floorSoc = floor; p.pollMin = poll
        p.gpvUrl = gpvUrl
        p.gpvGroup = edits["gpvGroup"]!!.text.toString().ifBlank { "GPV4.1" }
        val host = TuyaCloud.HOSTS[hostIdx].first
        val id = edits["tuyaId"]!!.text.toString(); val sec = edits["tuyaSecret"]!!.text.toString()
        if (host != p.tuyaHost || id.trim() != p.tuyaId || sec.trim() != p.tuyaSecret) { p.cloudToken = ""; p.cloudTokenExp = 0 }
        p.tuyaHost = host; p.tuyaId = id; p.tuyaSecret = sec
        p.plugMode = MODES[modeIdx].first
        p.plugIp = edits["plugIp"]!!.text.toString(); p.plugVer = ver
        p.dp = edits["dp"]!!.text.toString().ifBlank { "1" }
        p.localKey = key
        p.p.edit().putLong("localFailAt", 0).apply()
        p.addLog("Налаштування збережено")
        renderSettings()
        toast("Збережено")
        refreshNow()
        return true
    }

    /** Список пристроїв із хмари: вибрана розетка дає ID і local_key. */
    private fun findDevices() {
        if (!save()) return
        Thread {
            try {
                val list = TuyaCloud(p).devices()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (list.isEmpty()) toast("У проєкті немає пристроїв. Прив'яжіть акаунт Smart Life: Devices → Link App Account")
                    else MaterialAlertDialogBuilder(this).setTitle("Розетка бойлера")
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
                if (p.localKey.toByteArray(Charsets.UTF_8).size == 16) {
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
            "Обмеження батареї: ${if (batt) "вимкнено" else "діють, Android може пригальмовувати автоматику"}\n" +
            "Сповіщення: ${if (Notify.permitted(this)) "дозволено" else "заборонено"}"
        permText.setTextColor(color(if (exact && batt) M.attr.colorOnSurfaceVariant else androidx.appcompat.R.attr.colorError))
    }

    private fun renderSettings() {
        manualNote.text = "Має пріоритет над правилами на ${p.overrideH} год. Ручне «увімкнути» без мережі знімається при SoC ≤ ${p.floorSoc}%."
        stationText.text = if (p.token.isEmpty()) "Вхід не виконано" else "Станція: ${p.stationName.ifEmpty { p.sid }}"
        plugText.text = if (p.devId.isEmpty()) "Розетку не вибрано" else "${p.devName.ifEmpty { "Розетка" }} · ${p.devId}"
    }

    private fun render() {
        val s = p.snap
        val warns = mutableListOf<String>()
        if (!p.controller) warns.add("Автоматика на цьому телефоні вимкнена, лише перегляд")
        s.optString("ksErr").takeIf { it.isNotEmpty() }?.let { warns.add(it) }
        s.optString("plugErr").takeIf { it.isNotEmpty() }?.let { warns.add(it) }
        warnLine.text = warns.joinToString("\n")
        warnLine.visibility = if (warns.isEmpty()) View.GONE else View.VISIBLE

        // головна картка: заряд, мережа, бойлер, рішення
        val on = s.has("plugOn") && s.optBoolean("plugOn")
        val island = s.optBoolean("island")
        heroCard.setCardBackgroundColor(color(if (s.has("soc") && island) M.attr.colorTertiaryContainer else M.attr.colorPrimaryContainer))
        val ink = color(if (s.has("soc") && island) M.attr.colorOnTertiaryContainer else M.attr.colorOnPrimaryContainer)
        listOf(socBig, gridLine, boilerLine, reasonLine).forEach { it.setTextColor(ink) }
        socBig.text = if (s.has("soc")) "${s.optDouble("soc").toInt()}%" else "—"
        gridLine.text = when {
            !s.has("soc") -> if (s.length() == 0) "Ще немає даних" else "Немає даних станції"
            island -> "Без мережі · від АКБ"
            else -> "Мережа є"
        } + (if (s.optLong("tData") > 0) " · дані ${Engine.hm(s.optLong("tData"))}" else "")
        val via = when (s.optString("via")) { "local" -> " · локально"; "cloud" -> " · хмара"; else -> "" }
        boilerLine.text = when { !s.has("plugOn") -> "Бойлер: невідомо"; on -> "Бойлер увімкнено"; else -> "Бойлер вимкнено" } +
            (if (s.has("powerW")) " · ${s.optDouble("powerW").toInt()} Вт" else "")
        reasonLine.text = s.optString("reason", "").ifEmpty { "—" } + via

        val L = mutableListOf<String>()
        if (s.has("ovOn")) L.add("Ручний режим до ${Engine.hm(s.optLong("ovUntil"))}")
        if (s.has("load")) L.add("Навантаження дому: ${s.optDouble("load").toInt()} Вт")
        if (s.has("pv")) L.add("Сонце: ${s.optDouble("pv").toInt()} Вт")
        L.add(when {
            s.has("curA") -> "Графік: відключення зараз, мережа о ${Engine.hm(s.optLong("curB"))}"
            s.has("nextA") -> "Графік: наступне ${day(s.optLong("nextA"))}${Engine.hm(s.optLong("nextA"))}–${Engine.hm(s.optLong("nextB"))}"
            else -> "Графік: відключень не заплановано"
        })
        if (s.has("at")) L.add("Оновлено ${Engine.hm(s.optLong("at"))}" + (if (p.controller && s.has("wake")) " · наступна перевірка ${Engine.hm(s.optLong("wake"))}" else ""))
        details.text = L.joinToString("\n")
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
    private fun alert(t: String, m: String) {
        if (isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this).setTitle(t).setMessage(m).setPositiveButton("OK", null).show()
    }

    companion object {
        val TABS = listOf("Стан", "Правила", "Підключення", "Журнал")
        val TAB_ICONS = listOf(R.drawable.ic_tab_status, R.drawable.ic_tab_rules, R.drawable.ic_tab_conn, R.drawable.ic_tab_log)
        const val AUTHOR_URL = "https://www.linkedin.com/in/vladimirguk/"
        val MODES = listOf("auto" to "Локально, резерв – хмара", "local" to "Лише локально", "cloud" to "Лише хмара")
    }
}
