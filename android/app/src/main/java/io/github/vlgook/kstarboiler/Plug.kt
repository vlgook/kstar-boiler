package io.github.vlgook.kstarboiler

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager

/**
 * Розетка: спершу локально (якщо телефон у Wi-Fi), потім через хмару Tuya.
 * Режим «local» – лише локально, «cloud» – лише хмара, «auto» – локально з резервом у хмару.
 */
object Plug {
    data class Result(val on: Boolean?, val via: String, val error: String?, val powerW: Double? = null)

    private fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun read(ctx: Context): Result = run(ctx, null)
    fun set(ctx: Context, on: Boolean): Result = run(ctx, on)

    private fun run(ctx: Context, target: Boolean?): Result {
        val p = Prefs(ctx)
        if (p.devId.isEmpty()) return Result(null, "", "Розетку не вибрано")
        val errs = mutableListOf<String>()
        if (p.plugMode != "cloud") {
            // у режимі auto після невдалої локальної спроби 10 хв ідемо одразу в хмару (телефон, мабуть, не вдома)
            val backoff = p.plugMode == "auto" && p.tuyaId.isNotEmpty() &&
                System.currentTimeMillis() - p.p.getLong("localFailAt", 0) < 10 * 60_000L
            val hasKey = p.localKey.toByteArray(Charsets.UTF_8).size == 16
            if (hasKey && onWifi(ctx) && !backoff) {
                try {
                    val v = local(ctx, p, target)
                    p.p.edit().putLong("localFailAt", 0).apply()
                    if (v != null || target == null) return Result(v, "local", null)
                    errs.add("локально: немає підтвердження")
                } catch (e: Exception) {
                    p.p.edit().putLong("localFailAt", System.currentTimeMillis()).apply()
                    errs.add("локально: " + (e.message ?: e.javaClass.simpleName))
                }
            } else if (p.plugMode == "local") {
                errs.add(if (!hasKey) "немає local_key" else "телефон не в Wi-Fi")
            }
        }
        if (p.plugMode != "local") {
            val cloud = TuyaCloud(p)
            if (cloud.configured) {
                try {
                    if (target != null) cloud.set(p.devId, target)
                    val st = cloud.status(p.devId)
                    if (st.code != p.switchCode) p.switchCode = st.code
                    // хмара оновлює стан із затримкою: після команди довіряємо самій команді
                    return Result(if (target != null) target else st.on, "cloud", null, st.powerW)
                } catch (e: Exception) { errs.add("хмара: " + (e.message ?: e.javaClass.simpleName)) }
            } else errs.add("хмару Tuya не налаштовано")
        }
        return Result(null, "", errs.joinToString("; "))
    }

    /** Локальний обмін; за потреби шукає розетку в мережі (IP і версія протоколу) і повторює. */
    private fun local(ctx: Context, p: Prefs, target: Boolean?): Boolean? {
        val ip = p.plugIp.ifEmpty { p.p.getString("autoIp", "") ?: "" }
        val ver = p.plugVer.ifEmpty { p.p.getString("autoVer", "") ?: "" }
        if (ip.isNotEmpty() && ver.isNotEmpty()) {
            try {
                return exchange(p, ip, ver, target)
            } catch (e: TuyaLocal.KeyException) {
                throw e
            } catch (e: Exception) {
                // IP і версію задано вручну – шукати нема чого
                if (p.plugIp.isNotEmpty() && p.plugVer.isNotEmpty()) throw e
            }
        }
        // IP могла змінитися (DHCP) або ще невідома: слухаємо оголошення розетки
        val f = discover(ctx, p.devId) ?: throw Exception("розетку не знайдено в мережі (вкажіть IP і версію вручну)")
        val ip2 = p.plugIp.ifEmpty { f.ip }
        val ver2 = p.plugVer.ifEmpty { f.version }
        return exchange(p, ip2, ver2, target).also { remember(p, f.ip, f.version) }
    }

    private fun exchange(p: Prefs, ip: String, ver: String, target: Boolean?): Boolean? {
        val t = TuyaLocal(p.devId, p.localKey, ip, ver, p.dp.ifEmpty { "1" })
        return if (target == null) t.status() else t.set(target)
    }

    /** Знайдені IP і версію зберігаємо як «автоматичні»: поле порожнє в налаштуваннях означає пошук. */
    private fun remember(p: Prefs, ip: String, ver: String) {
        p.p.edit().putString("autoIp", ip).putString("autoVer", ver).apply()
    }

    fun discover(ctx: Context, devId: String): TuyaLocal.Companion.Found? {
        val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wm?.createMulticastLock("tuya-discovery")?.apply { setReferenceCounted(false); acquire() }
        try {
            return TuyaLocal.discover(devId)
        } finally { try { lock?.release() } catch (e: Exception) {} }
    }
}
