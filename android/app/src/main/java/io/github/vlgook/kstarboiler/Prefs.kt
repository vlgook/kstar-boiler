package io.github.vlgook.kstarboiler

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Налаштування й робочий стан застосунку – у файлі SharedPreferences `boiler`.
 * Ключі й токени (Access Secret, local_key, токени KSTAR і хмари Tuya) – в окремому файлі `boiler_secrets`:
 * правила бекапу Android (res/xml) його не включають, і в бекап-файл JSON він теж не потрапляє.
 * Роль «керуючий» – у файлі `boiler_local`, теж поза бекапом: телефон, відновлений з бекапу,
 * не стає керуючим, поки старий ще перемикає розетку.
 */
class Prefs(ctx: Context) {
    val p: SharedPreferences = ctx.getSharedPreferences("boiler", Context.MODE_PRIVATE)
    private val sec: SharedPreferences = ctx.getSharedPreferences(SECRETS_FILE, Context.MODE_PRIVATE)
    private val loc: SharedPreferences = ctx.getSharedPreferences(LOCAL_FILE, Context.MODE_PRIVATE)

    init {
        if (!migrated) {
            synchronized(migrateLock) {
                if (!migrated) {
                    // ключі вже в окремому файлі: застосунок працював на цьому телефоні з версії 1.4.1 (цей файл у бекап не йде)
                    val ranHere = sec.all.isNotEmpty()
                    moveSecrets()
                    encryptSecrets()
                    moveController(ctx, ranHere)
                    migrated = true
                }
            }
        }
    }

    /**
     * Версії до 1.4.1 включно тримали «керуючий» у `boiler.xml`, який іде в бекап Google і на новий телефон.
     * Переносимо прапорець у `boiler_local` лише там, де застосунок справді працював або оновлювався;
     * після свіжого встановлення з бекапу роль треба ввімкнути вручну.
     */
    private fun moveController(ctx: Context, ranHere: Boolean) {
        if (!p.contains("controller")) return
        val was = p.getBoolean("controller", false)
        val here = ranHere || try {
            val i = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            i.lastUpdateTime > i.firstInstallTime
        } catch (e: Exception) { false }
        if (was && here && !loc.contains("controller")) loc.edit().putBoolean("controller", true).commit()
        p.edit().remove("controller").commit()
    }

    /** Версії до 1.4.0 включно тримали ключі в `boiler.xml`, який іде в бекап Google: переносимо їх в окремий файл. */
    private fun moveSecrets() {
        val old = SECRET_KEYS.filter { p.contains(it) }
        if (old.isEmpty()) return
        val all = p.all
        val ed = sec.edit()
        for (k in old) {
            when (val v = all[k]) {
                is String -> if (!sec.contains(k)) ed.putString(k, SecretBox.encrypt(v.trim()))
                is Long -> if (!sec.contains(k)) ed.putLong(k, v)
            }
        }
        // спершу записуємо в новий файл, лише потім прибираємо зі старого
        if (ed.commit()) p.edit().apply { old.forEach { remove(it) } }.commit()
    }

    /** Прозоро шифрує наявні відкриті секрети у `boiler_secrets` ключем Android Keystore. */
    private fun encryptSecrets() {
        val all = sec.all
        val ed = sec.edit()
        var changed = false
        for (k in SECRET_KEYS) {
            val v = all[k] as? String ?: continue
            if (v.isEmpty() || SecretBox.isEncrypted(v)) continue
            val enc = SecretBox.encrypt(v)
            if (SecretBox.isEncrypted(enc)) {
                ed.putString(k, enc)
                changed = true
            }
        }
        if (changed) ed.commit()
    }

    private fun s(k: String, d: String = "") = p.getString(k, d) ?: d
    private fun i(k: String, d: Int) = p.getInt(k, d)
    private fun ps(k: String, v: String) = p.edit().putString(k, v).apply()
    private fun pi(k: String, v: Int) = p.edit().putInt(k, v).apply()

    // ---- роль ----
    /** Автоматика працює лише на «керуючому» телефоні; на інших – тільки перегляд і ручні кнопки. */
    var controller: Boolean
        get() = loc.getBoolean("controller", false)
        set(v) = loc.edit().putBoolean("controller", v).apply()

    // ---- KSTAR Sync ----
    var token by secStr("ksToken")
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
    var tuyaSecret by secStr("tuyaSecret")
    var devId by str("devId")
    var devName by str("devName")
    var localKey by secStr("localKey")
    var switchCode by str("switchCode", "switch_1")
    var dp by str("dp", "1")
    var plugIp by str("plugIp")            // порожньо – шукати в мережі
    var plugVer by str("plugVer")          // порожньо – визначити автоматично
    var plugMode by str("plugMode", "auto") // auto | local | cloud

    // ---- робочий стан ----
    var cloudToken by secStr("cloudToken")
    var cloudTokenExp: Long
        get() = sec.getLong("cloudTokenExp", 0)
        set(v) = sec.edit().putLong("cloudTokenExp", v).apply()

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
    fun addLog(text: String) = synchronized(logLock) {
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

    /** Як [str], але у файлі ключів, зашифрованому Android Keystore і виключеному з бекапів. */
    private fun secStr(k: String) = object : kotlin.properties.ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) =
            SecretBox.decrypt(sec.getString(k, "") ?: "")
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) =
            sec.edit().putString(k, SecretBox.encrypt(value.trim())).apply()
    }

    private fun int(k: String, d: Int) = object : kotlin.properties.ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = i(k, d)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Int) = pi(k, value)
    }

    companion object {
        private val migrateLock = Any()
        private val logLock = Any()
        @Volatile private var migrated = false
        const val SECRETS_FILE = "boiler_secrets"
        /** Стан лише цього телефона (роль «керуючий»): не йде ні в бекап Google, ні в бекап-файл JSON. */
        const val LOCAL_FILE = "boiler_local"
        /** Ключі, що лежать лише в [SECRETS_FILE]. */
        val SECRET_KEYS = setOf("ksToken", "tuyaSecret", "localKey", "cloudToken", "cloudTokenExp")
        const val DEFAULT_GPV_URL = "https://raw.githubusercontent.com/uapowerguardkit/outage-data-ua/main/data/kyiv-region.json"
    }
}
