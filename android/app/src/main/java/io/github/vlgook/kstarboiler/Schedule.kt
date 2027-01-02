package io.github.vlgook.kstarboiler

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId

/**
 * Графік відключень черги (за замовчуванням Київщина, GPV4.1) з дзеркала outage-data-ua – те саме джерело, що в kstar-status.
 * Файл перечитується не частіше ніж раз на 30 хв, між запитами береться з кешу.
 */
object Schedule {
    private val KYIV: ZoneId = try { ZoneId.of("Europe/Kyiv") } catch (e: Exception) { ZoneId.of("Europe/Kiev") }
    private const val TTL = 30 * 60_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("boiler_gpv", Context.MODE_PRIVATE)

    /** Відключення [початок, кінець] у мс, відсортовані й злиті. Порожньо, якщо графіка немає. */
    fun outages(ctx: Context, url: String, group: String): List<LongArray> {
        if (url.isEmpty() || group.isEmpty()) return emptyList()
        val p = prefs(ctx)
        var json = if (p.getString("url", "") == url) p.getString("json", "") ?: "" else ""
        if (json.isEmpty() || System.currentTimeMillis() - p.getLong("at", 0) > TTL) {
            try {
                val sep = if ('?' in url) "&t=" else "?t="
                val c = URL(url + sep + System.currentTimeMillis() / 600_000).openConnection() as HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 20000
                val fetched = try {
                    if (c.responseCode !in 200..299) throw Exception("HTTP ${c.responseCode}")
                    c.inputStream.bufferedReader().use { it.readText() }
                } finally { c.disconnect() }
                // перевіряємо структуру до перезапису кешу, щоб помилка проксі чи captive portal не стерла робочий графік
                if (JSONObject(fetched).optJSONObject("fact")?.optJSONObject("data") != null) {
                    json = fetched
                    p.edit().putString("url", url).putString("json", json).putLong("at", System.currentTimeMillis()).apply()
                }
            } catch (e: Exception) {
                if (json.isEmpty()) return emptyList()
            }
        }
        return try { parse(json, group) } catch (e: Exception) { emptyList() }
    }

    /** fact.data: {північ за Києвом у Unix-секундах: {GPV4.1: {"1": yes|no|first|second|…, …, "24": …}}} */
    fun parse(json: String, g: String): List<LongArray> {
        val data = JSONObject(json).optJSONObject("fact")?.optJSONObject("data") ?: return emptyList()
        val out = mutableListOf<LongArray>()
        for (k in data.keys()) {
            val day = k.toLongOrNull() ?: continue
            val h = data.optJSONObject(k)?.optJSONObject(g) ?: continue
            for (i in 1..24) {
                slotInterval(day, i, h.optString(i.toString()))?.let { out.add(it) }
            }
        }
        return merge(out)
    }

    /** Інтервал відключення [початок, кінець] у мс для слота години 1..24 з урахуванням DST у Europe/Kyiv. */
    fun slotInterval(dayEpochSec: Long, hour1to24: Int, state: String): LongArray? {
        val (a, b) = when (state) {
            "no" -> 0 to 60; "first" -> 0 to 30; "second" -> 30 to 60; else -> return null
        }
        val date = Instant.ofEpochSecond(dayEpochSec).atZone(KYIV).toLocalDate()
        val startDt = date.atTime(hour1to24 - 1, a)
        val endDt = if (b == 60) date.atTime(hour1to24 - 1, 0).plusHours(1) else date.atTime(hour1to24 - 1, b)
        val startMs = startDt.atZone(KYIV).toInstant().toEpochMilli()
        val endMs = endDt.atZone(KYIV).toInstant().toEpochMilli()
        return if (endMs > startMs) longArrayOf(startMs, endMs) else null
    }

    /** Сортує й зливає суміжні або перекривні інтервали [початок, кінець]. */
    fun merge(intervals: List<LongArray>): List<LongArray> {
        val m = mutableListOf<LongArray>()
        intervals.sortedBy { it[0] }.forEach { v ->
            val l = m.lastOrNull()
            if (l != null && v[0] <= l[1]) l[1] = maxOf(l[1], v[1]) else m.add(v.copyOf())
        }
        return m
    }

    /** Найближче відключення, що ще не почалося. */
    fun next(outages: List<LongArray>, now: Long): LongArray? = outages.firstOrNull { it[0] > now }

    /** Відключення, що триває зараз за графіком. */
    fun current(outages: List<LongArray>, now: Long): LongArray? = outages.firstOrNull { it[0] <= now && now < it[1] }
}
