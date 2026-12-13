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
                val c = URL(url + "?t=" + System.currentTimeMillis() / 600_000).openConnection() as HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 20000
                json = c.inputStream.bufferedReader().use { it.readText() }
                c.disconnect()
                p.edit().putString("url", url).putString("json", json).putLong("at", System.currentTimeMillis()).apply()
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
                val (a, b) = when (h.optString(i.toString())) {
                    "no" -> 0 to 60; "first" -> 0 to 30; "second" -> 30 to 60; else -> continue
                }
                val start = Instant.ofEpochSecond(day).atZone(KYIV).plusHours((i - 1).toLong())
                out.add(longArrayOf(start.plusMinutes(a.toLong()).toInstant().toEpochMilli(), start.plusMinutes(b.toLong()).toInstant().toEpochMilli()))
            }
        }
        val m = mutableListOf<LongArray>()
        out.sortedBy { it[0] }.forEach { v -> val l = m.lastOrNull(); if (l != null && v[0] <= l[1]) l[1] = maxOf(l[1], v[1]) else m.add(v.copyOf()) }
        return m
    }

    /** Найближче відключення, що ще не почалося. */
    fun next(outages: List<LongArray>, now: Long): LongArray? = outages.firstOrNull { it[0] > now }

    /** Відключення, що триває зараз за графіком. */
    fun current(outages: List<LongArray>, now: Long): LongArray? = outages.firstOrNull { it[0] <= now && now < it[1] }
}
