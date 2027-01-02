package io.github.vlgook.kstarboiler

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Клієнт порталу KSTAR Sync: ті самі запити, що й у kstar-status (токен – із localStorage порталу). */
class Kstar(private val token: String) {
    class AuthException : Exception("AUTH")

    private val base = "https://sync.ksdatacloud.com/api"

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    private fun call(path: String, body: String? = null): Any? {
        val c = URL(base + path).openConnection() as HttpURLConnection
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
        }
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept-Language", "en")
        c.setRequestProperty("Accept", "application/json")
        try {
            if (body != null) c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code == 401) throw AuthException()
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw Exception("KSTAR HTTP $code")
            val j = JSONObject(text)
            if (j.optInt("code") == 401) throw AuthException()
            if (j.optInt("code") != 200) throw Exception("KSTAR ${j.optInt("code")} ${j.optString("msg")}")
            return j.opt("data")
        } finally {
            c.disconnect()
        }
    }

    data class Station(val sid: String, val name: String)
    data class Info(val sid: String, val name: String, val cid: String, val tz: String)

    fun stations(): List<Station> {
        val d = call("/web/station/list/page/v2", "{\"current\":1,\"size\":100}") as? JSONObject ?: return emptyList()
        val l = d.optJSONArray("list") ?: JSONArray()
        return (0 until l.length()).mapNotNull { l.optJSONObject(it) }
            .map { Station(it.optString("stationId"), it.optString("stationName")) }
            .filter { it.sid.isNotEmpty() }
    }

    fun info(sid: String): Info {
        val d = call("/web/station/manager/getinfo?stationId=${enc(sid)}") as? JSONObject ?: throw Exception("KSTAR: немає даних станції")
        val cid = d.optJSONArray("collectList")?.optString(0) ?: ""
        if (cid.isEmpty()) throw Exception("KSTAR: у станції немає колектора")
        var tz = d.optString("timeZone").ifEmpty { "Europe/Kiev" }
        tz = try { ZoneId.of(tz); tz } catch (e: Exception) { "Europe/Kiev" }
        return Info(sid, d.optString("stationName"), cid, tz)
    }

    /** Поточний стан: заряд, острівний режим, час останнього запису станції. */
    data class Live(val soc: Double, val island: Boolean, val tData: Long, val load: Double, val pv: Double)

    fun live(cid: String, tz: String): Live {
        val ecid = enc(cid)
        val logic = call("/residential/device/detail/logic?collectId=$ecid&refreshFlag=false") as? JSONObject ?: JSONObject()
        val nav = call("/residential/device/detail/navigation/data?collectId=$ecid") as? JSONObject ?: JSONObject()
        val ver = call("/residential/device/detail/overview/version?deviceId=$ecid&stime=${stime(tz)}") as? JSONObject ?: JSONObject()
        val sys = ver.optString("System Status") + " " + ver.optString("INV Status")
        return Live(
            soc = logic.optString("battery_soc").toDoubleOrNull() ?: Double.NaN,
            island = Regex("island|off.?grid", RegexOption.IGNORE_CASE).containsMatchIn(sys),
            tData = parseTime(nav.optString("saveTime"), tz),
            load = logic.optString("load_power").toDoubleOrNull() ?: Double.NaN,
            pv = logic.optString("pv_power").toDoubleOrNull() ?: Double.NaN
        )
    }

    private fun stime(tz: String): String =
        ZonedDateTime.now(zone(tz)).format(DateTimeFormatter.ofPattern("yyyy-MM-dd+HH:mm:ss"))

    companion object {
        fun zone(tz: String): ZoneId = try { ZoneId.of(tz) } catch (e: Exception) { ZoneId.of("Europe/Kiev") }

        fun parseTime(s: String, tz: String): Long {
            val m = Regex("(\\d{4}-\\d\\d-\\d\\d)[ T+](\\d\\d:\\d\\d(?::\\d\\d)?)").find(s) ?: return 0L
            val t = m.groupValues[2].let { if (it.length == 5) "$it:00" else it }
            return try {
                LocalDateTime.parse(m.groupValues[1] + "T" + t).atZone(zone(tz)).toInstant().toEpochMilli()
            } catch (e: Exception) { 0L }
        }
    }
}
