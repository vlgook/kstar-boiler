package io.github.vlgook.kstarboiler

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Усі налаштування й робочий стан застосунку в одному файлі SharedPreferences. */
class Prefs(ctx: Context) {
    val p: SharedPreferences = ctx.getSharedPreferences("boiler", Context.MODE_PRIVATE)

    private fun s(k: String, d: String = "") = p.getString(k, d) ?: d
    private fun i(k: String, d: Int) = p.getInt(k, d)
    private fun ps(k: String, v: String) = p.edit().putString(k, v).apply()
    private fun pi(k: String, v: Int) = p.edit().putInt(k, v).apply()

    // ---- роль ----
    /** Автоматика працює лише на «керуючому» телефоні; на інших – тільки перегляд і ручні кнопки. */
    var controller: Boolean
        get() = p.getBoolean("controller", false)
        set(v) = p.edit().putBoolean("controller", v).apply()

    // ---- KSTAR Sync ----
    var token by str("ksToken")
    var sid by str("ksSid")
    var cid by str("ksCid")
    var tz by str("ksTz", "Europe/Kiev")
    var stationName by str("ksName")

    // ---- правила ----
    var socOn by int("socOn", 80)          // вмикати при SoC ≥
    var socOff by int("socOff", 40)        // вимикати при SoC ≤
    var pauseMin by int("pauseMin", 15)    // мережа повернулася за графіком: не вмикати стільки хвилин
    var pauseUnschedMin by int("pauseUnschedMin", 30) // мережа повернулася поза графіком
    var shortGridH by int("shortGridH", 2) // за графіком мережа буде менше стількох годин…
    var pauseShortMin by int("pauseShortMin", 45) // …тоді пауза після повернення стільки хвилин
    var tolMin by int("tolMin", 15)        // допуск «за графіком»: ± хвилин від початку/кінця вікна
    var socOffUnsched by int("socOffUnsched", 50) // поріг вимкнення в аварійному острові
    var capKwh by int("capKwh", 10)        // ємність АКБ, кВт·год (2× BluE-Pack)
    var reserveSoc by int("reserveSoc", 20) // резерв АКБ в острові за графіком, %
    var boilerW by int("boilerW", 1200)    // потужність ТЕНа, Вт
    var leadMin by int("leadMin", 5)       // без мережі вимикати за стільки хвилин до її появи за графіком
    var overrideH by int("overrideH", 2)   // тривалість ручного режиму, год
    var floorSoc by int("floorSoc", 25)    // ручне «увімкнено» скасовується без мережі при SoC ≤
    var pollMin by int("pollMin", 3)       // опитування, хв (2–5)

    // ---- графік відключень ----
    var gpvUrl by str("gpvUrl", DEFAULT_GPV_URL)
    var gpvGroup by str("gpvGroup", "GPV4.1")

    // ---- Tuya ----
    var tuyaHost by str("tuyaHost", "openapi.tuyaeu.com")
    var tuyaId by str("tuyaId")
    var tuyaSecret by str("tuyaSecret")
    var devId by str("devId")
    var devName by str("devName")
    var localKey by str("localKey")
    var switchCode by str("switchCode", "switch_1")
    var dp by str("dp", "1")
    var plugIp by str("plugIp")            // порожньо – шукати в мережі
    var plugVer by str("plugVer")          // порожньо – визначити автоматично
    var plugMode by str("plugMode", "auto") // auto | local | cloud

    // ---- робочий стан ----
    var cloudToken by str("cloudToken")
    var cloudTokenExp: Long
        get() = p.getLong("cloudTokenExp", 0)
        set(v) = p.edit().putLong("cloudTokenExp", v).apply()

    /** Робочий стан циклу (JSON): lastIsland, gridBackAt, lastWanted, lastCmd, lastCmdAt, ovOn, ovUntil, errors… */
    var state: JSONObject
        get() = try { JSONObject(s("state", "{}")) } catch (e: Exception) { JSONObject() }
        set(v) = ps("state", v.toString())

    /** Знімок для екрана: останні дані станції, розетки й рішення. */
    var snap: JSONObject
        get() = try { JSONObject(s("snap", "{}")) } catch (e: Exception) { JSONObject() }
        set(v) = ps("snap", v.toString())

    fun log(): JSONArray = try { JSONArray(s("log", "[]")) } catch (e: Exception) { JSONArray() }

    /** Журнал подій: останні 60 записів. */
    fun addLog(text: String) {
        val l = log()
        val out = JSONArray()
        val from = maxOf(0, l.length() - 59)
        for (k in from until l.length()) out.put(l.get(k))
        out.put(JSONObject().put("at", System.currentTimeMillis()).put("t", text))
        ps("log", out.toString())
    }

    private fun str(k: String, d: String = "") = object : kotlin.properties.ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = s(k, d)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) = ps(k, value.trim())
    }

    private fun int(k: String, d: Int) = object : kotlin.properties.ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = i(k, d)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Int) = pi(k, value)
    }

    companion object {
        const val DEFAULT_GPV_URL = "https://raw.githubusercontent.com/uapowerguardkit/outage-data-ua/main/data/kyiv-region.json"
    }
}
