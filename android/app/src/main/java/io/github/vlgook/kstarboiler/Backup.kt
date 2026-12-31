package io.github.vlgook.kstarboiler

import android.content.Context
import android.net.Uri
import org.json.JSONObject

/**
 * Бекап налаштувань у файл JSON (без шифрування) і відновлення з нього.
 * У файл не потрапляють ключі й токени ([Prefs.SECRET_KEYS]: Access Secret, local_key, сесія KSTAR,
 * токен хмари Tuya), робочий стан, журнал і роль «керуючий»: її вмикають вручну лише на одному телефоні.
 * Після відновлення треба ввести Access Secret, оновити local_key з хмари й увійти в KSTAR Sync.
 */
object Backup {
    const val APP = "kstar-boiler"
    private val SKIP = Prefs.SECRET_KEYS + setOf(
        "state", "snap", "log", "localFailAt", "alarmAt", "tab", "controller"
    )
    /** Старі файли бекапу ще містять ці ключі: їх відновлюємо, але у файл ключів, а не в налаштування. */
    private val LEGACY_KEYS = setOf("tuyaSecret", "localKey")

    fun export(ctx: Context, uri: Uri): Int {
        val p = Prefs(ctx)
        val prefs = JSONObject()
        for ((k, v) in p.p.all) {
            if (k in SKIP || v == null) continue
            val t = when (v) { is String -> "s"; is Int -> "i"; is Long -> "l"; is Boolean -> "b"; is Float -> "f"; else -> continue }
            prefs.put(k, JSONObject().put("t", t).put("v", v))
        }
        val root = JSONObject()
            .put("app", APP)
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("created", System.currentTimeMillis())
            .put("prefs", prefs)
        ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(root.toString(2).toByteArray()) }
            ?: throw Exception("Не вдалося записати файл")
        return prefs.length()
    }

    fun restore(ctx: Context, uri: Uri): Int {
        val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw Exception("Не вдалося прочитати файл")
        val root = try { JSONObject(text) } catch (e: Exception) { throw Exception("Це не файл бекапу KSTAR Бойлер") }
        if (root.optString("app") != APP) throw Exception("Це не файл бекапу KSTAR Бойлер")
        val prefs = root.optJSONObject("prefs") ?: throw Exception("У файлі немає налаштувань")
        val p = Prefs(ctx)
        val ed = p.p.edit()
        var n = 0
        val legacy = mutableMapOf<String, String>()
        for (k in prefs.keys()) {
            if (k in LEGACY_KEYS) {
                val o = prefs.optJSONObject(k)
                if (o != null && o.optString("t") == "s" && o.optString("v").isNotBlank()) { legacy[k] = o.optString("v"); n++ }
                continue
            }
            if (k in SKIP) continue
            val o = prefs.optJSONObject(k) ?: continue
            // дата-центр Tuya лише зі списку: підроблений файл не повинен відправити ключі на чужий сервер
            if (k == "tuyaHost" && TuyaCloud.HOSTS.none { it.first == o.optString("v") }) continue
            when (o.optString("t")) {
                "s" -> ed.putString(k, o.optString("v"))
                "i" -> ed.putInt(k, o.optInt("v"))
                "l" -> ed.putLong(k, o.optLong("v"))
                "b" -> ed.putBoolean(k, o.optBoolean("v"))
                "f" -> ed.putFloat(k, o.optDouble("v").toFloat())
                else -> continue
            }
            n++
        }
        // токен хмари Tuya отримаємо заново; локальну адресу розетки знайдемо в мережі нового телефона
        ed.putLong("localFailAt", 0)
        ed.commit()
        legacy["tuyaSecret"]?.let { p.tuyaSecret = it }
        legacy["localKey"]?.let { p.localKey = it }
        p.cloudToken = ""
        p.cloudTokenExp = 0
        p.addLog("Налаштування відновлено з бекапу (${root.optString("appVersion")})")
        return n
    }
}
