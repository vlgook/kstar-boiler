package io.github.vlgook.kstarboiler

import android.content.Context
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Один цикл: дані станції → графік → стан розетки → рішення → команда → журнал і сповіщення. */
object Engine {
    private val lock = Any()
    private var lastWearTs = 0L
    private fun nextWearTs(now: Long): Long {
        lastWearTs = maxOf(now, lastWearTs + 1L)
        return lastWearTs
    }
    private val KYIV: ZoneId = try { ZoneId.of("Europe/Kyiv") } catch (e: Exception) { ZoneId.of("Europe/Kiev") }
    private val HM = DateTimeFormatter.ofPattern("HH:mm").withZone(KYIV)
    fun hm(ms: Long): String = HM.format(Instant.ofEpochMilli(ms))

    private const val N_EVENT = 10
    private const val N_MANUAL = 11
    private const val N_KSTAR = 12
    private const val N_PLUG = 13

    /** [act] = false – лише оновити знімок для екрана (не керуючий телефон). Повертає знімок. */
    fun cycle(ctx: Context, act: Boolean = Prefs(ctx).controller): JSONObject {
        val snap = synchronized(lock) {
            val p = Prefs(ctx)
            val st = p.state
            val now = System.currentTimeMillis()
            val snap = JSONObject().put("at", now).put("act", act)

            // ---- станція ----
            var dataOk = false
            var island = false
            var soc = Double.NaN
            var tData = 0L
            var ksErr = ""
            if (p.token.isEmpty() || p.cid.isEmpty()) ksErr = "Увійдіть у KSTAR Sync"
            else try {
                val l = Kstar(p.token).live(p.cid, p.tz)
                soc = l.soc; island = l.island; tData = l.tData
                dataOk = l.tData > 0 && now - l.tData <= 15 * 60_000L && soc.isFinite()
                if (!dataOk) ksErr = if (l.tData > 0) "Станція не передає дані з ${hm(l.tData)}" else "Станція не передає дані"
                if (soc.isFinite()) snap.put("soc", soc)
                snap.put("island", island).put("tData", l.tData)
                if (l.load.isFinite()) snap.put("load", l.load)
                if (l.pv.isFinite()) snap.put("pv", l.pv)
            } catch (e: Kstar.AuthException) {
                ksErr = "Сесія KSTAR Sync завершилась – увійдіть знову"
            } catch (e: Exception) {
                ksErr = "KSTAR: " + (e.message ?: e.javaClass.simpleName)
            }
            snap.put("dataOk", dataOk).put("ksErr", ksErr)

            // ---- графік ----
            val outs = try { Schedule.outages(ctx, p.gpvUrl, p.gpvGroup) } catch (e: Exception) { emptyList() }
            val next = Schedule.next(outs, now)
            if (next != null) snap.put("nextA", next[0]).put("nextB", next[1])
            Schedule.current(outs, now)?.let { snap.put("curA", it[0]).put("curB", it[1]) }
            val tol = p.tolMin * 60_000L
            // вікно, у яке потрапляє зникнення мережі (з допуском до початку), і чи повернення збігається з кінцем вікна (± допуск)
            fun windowForLoss(t: Long) = outs.firstOrNull { t >= it[0] - tol && t <= it[1] }
            fun scheduledReturn(t: Long) = outs.any { Math.abs(t - it[1]) <= tol }

            // перехід мережа ↔ острів: від нього залежать пауза й пороги
            if (dataOk) {
                val prev = if (st.has("lastIsland")) st.getBoolean("lastIsland") else null
                if (prev == true && !island) {
                    val sched = scheduledReturn(now)
                    // за графіком і до наступного відключення мало часу – довша пауза, щоб станція встигла дозарядитися
                    val gridLeft = if (next != null) next[0] - now else Long.MAX_VALUE
                    val short = sched && gridLeft < p.shortGridH * 3_600_000L
                    val pause = when { short -> p.pauseShortMin; sched -> p.pauseMin; else -> p.pauseUnschedMin }
                    st.put("pauseUntil", now + pause * 60_000L)
                    st.remove("islandSched"); st.remove("islandEnd")
                    val why = when {
                        short -> "за графіком, до наступного відключення ${gridLeft / 3_600_000} год ${gridLeft / 60_000 % 60} хв"
                        sched -> "за графіком"
                        else -> "поза графіком"
                    }
                    p.addLog("Мережа з'явилася $why, SoC ${soc.toInt()}%: пауза $pause хв")
                }
                if (island && (prev == false || !st.has("islandSched"))) {
                    // нове відключення (або застосунок стартував уже в острові)
                    val w = windowForLoss(now)
                    st.put("islandSched", w != null).put("islandEnd", w?.get(1) ?: 0L)
                    st.put("pauseUntil", 0L)
                    if (prev == false) p.addLog("Мережа зникла ${if (w != null) "за графіком, до ${hm(w[1])}" else "поза графіком"}, SoC ${soc.toInt()}%")
                }
                // графік могли змінити під час відключення: кінець вікна щоразу беремо з актуального файла
                if (island && st.optBoolean("islandSched", false)) {
                    outs.firstOrNull { now >= it[0] - tol && now <= it[1] + tol }?.let { st.put("islandEnd", it[1]) }
                }
                st.put("lastIsland", island)
            }

            // ---- розетка ----
            val pr = Plug.read(ctx)
            val readAt = System.currentTimeMillis()
            var plugOn = pr.on
            // хмара оновлює стан із затримкою: одразу після нашої команди не перекриваємо її старим статусом
            if (pr.via == "cloud" && st.has("lastCmd") && readAt - st.optLong("lastCmdAt", 0) < 30_000L) {
                plugOn = st.getBoolean("lastCmd")
            }
            if (plugOn != null) {
                // ручне втручання: стан відрізняється від нашої останньої команди, а розетка була на зв'язку й минулого циклу
                val seenRecently = readAt - st.optLong("plugSeenAt", 0) < (p.pollMin + 3) * 60_000L
                if (act && st.has("lastCmd") && plugOn != st.getBoolean("lastCmd") && readAt - st.optLong("lastCmdAt", 0) > 90_000L && seenRecently) {
                    val until = readAt + p.overrideH * 3600_000L
                    st.put("ovOn", plugOn).put("ovUntil", until)
                    st.put("lastCmd", plugOn).put("lastCmdAt", readAt)
                    val msg = "Розетку " + (if (plugOn) "увімкнули" else "вимкнули") + " вручну. Автоматика повернеться о ${hm(until)}"
                    p.addLog(msg)
                    Notify.post(ctx, Notify.CH_ALERTS, N_MANUAL, "Ручне керування бойлером", msg)
                } else if (!st.has("lastCmd")) {
                    st.put("lastCmd", plugOn).put("lastCmdAt", readAt)
                }
                st.put("plugSeenAt", readAt)
            }

            // навантаження дому без бойлера: згладжене середнє, оновлюється лише на новому свіжому записі станції
            val rawLoad = snap.optDouble("load", Double.NaN)
            val prevAvg = st.optDouble("loadAvg", Double.NaN)
            var loadNoBoiler = prevAvg
            if (dataOk && rawLoad.isFinite() && (prevAvg.isNaN() || tData != st.optLong("loadAvgAt", 0))) {
                val boilerOn = plugOn ?: st.optBoolean("lastCmd", false)
                val x = maxOf(0.0, rawLoad - (if (boilerOn) p.boilerW else 0))
                loadNoBoiler = if (prevAvg.isNaN()) x else prevAvg * 0.6 + x * 0.4
                st.put("loadAvg", loadNoBoiler).put("loadAvgAt", tData)
            }

            // ---- рішення ----
            var ovOn: Boolean? = if (st.has("ovOn") && st.optLong("ovUntil") > now) st.getBoolean("ovOn") else null
            if (ovOn == null && st.has("ovOn")) {
                st.remove("ovOn"); st.remove("ovUntil")
                p.addLog("Ручний режим завершився, керують правила")
            }
            val cfg = Rules.Cfg(p.socOn, p.socOff, p.socOffUnsched, p.leadMin, p.floorSoc, p.capKwh.toDouble(), p.reserveSoc, p.tolMin)
            // вікно, що триває зараз або закінчилося не більше ніж tolMin тому
            val curWin = outs.firstOrNull { now >= it[0] && now <= it[1] + tol }
            val inp = Rules.In(now, dataOk, island, soc, st.optLong("pauseUntil", 0), curWin?.get(1) ?: 0L,
                if (st.has("lastWanted")) st.getBoolean("lastWanted") else null, plugOn, ovOn, st.optLong("ovUntil", 0),
                unsched = island && !st.optBoolean("islandSched", false), schedEnd = st.optLong("islandEnd", 0), loadW = loadNoBoiler)
            val out = Rules.decide(inp, cfg)
            if (out.cancelOverride) {
                st.remove("ovOn"); st.remove("ovUntil"); ovOn = null
                p.addLog(out.reason)
                Notify.post(ctx, Notify.CH_ALERTS, N_MANUAL, "Ручний режим скасовано", out.reason)
            }
            snap.put("reason", out.reason)
            if (out.want != null) snap.put("want", out.want)

            // ---- дія ----
            var plugErr = pr.error ?: ""
            if (act && out.want != null) {
                // правила запам'ятовують своє рішення, ручний режим – ні: після нього повертається попередній стан правил
                if (out.remember) st.put("lastWanted", out.want)
                if (plugOn != out.want) {
                    val r = Plug.set(ctx, out.want)
                    if (r.error == null) {
                        val setAt = System.currentTimeMillis()
                        plugOn = r.on ?: out.want
                        plugErr = ""
                        st.put("lastCmd", out.want).put("lastCmdAt", setAt).put("plugSeenAt", setAt)
                        val msg = (if (out.want) "Бойлер увімкнено" else "Бойлер вимкнено") + ": " + out.reason
                        p.addLog("$msg (${if (r.via == "local") "локально" else "хмара"})")
                        Notify.post(ctx, Notify.CH_EVENTS, N_EVENT, if (out.want) "Бойлер увімкнено" else "Бойлер вимкнено", out.reason)
                    } else plugErr = r.error
                }
            }
            snap.put("plugErr", plugErr).put("via", pr.via)
            if (plugOn != null) snap.put("plugOn", plugOn)
            pr.powerW?.takeIf { it.isFinite() }?.let { snap.put("powerW", it) }
            if (ovOn != null) snap.put("ovOn", ovOn).put("ovUntil", st.optLong("ovUntil"))

            // ---- помилки: сповіщення один раз, поки помилка не зміниться ----
            if (act) {
                alert(ctx, p, st, "errKs", ksErr, N_KSTAR, "Немає даних станції KSTAR", "Дані станції знову надходять")
                alert(ctx, p, st, "errPlug", plugErr, N_PLUG, "Розетка бойлера не відповідає", "Розетка знову на зв'язку")
            }

            // ---- коли прокидатися наступного разу ----
            var wake = now + p.pollMin.coerceIn(2, 5) * 60_000L
            fun soonest(t: Long) { if (t > now && t < wake) wake = maxOf(t, now + 15_000L) }
            // прокинутися за leadMin до кінця поточного вікна відключення (мережа має з'явитися)
            outs.firstOrNull { now >= it[0] && now <= it[1] + tol }?.let {
                val leadAt = it[1] - p.leadMin * 60_000L
                if (p.leadMin > 0 && now < leadAt) soonest(leadAt + 2_000L)
                soonest(it[1] + tol + 5_000L)
            }
            if (next != null && p.leadMin > 0) {
                val leadAt = next[1] - p.leadMin * 60_000L
                if (now < leadAt) soonest(leadAt + 2_000L)
            }
            val pu = st.optLong("pauseUntil", 0)
            if (pu > now) soonest(pu + 5_000L)
            if (ovOn != null) soonest(st.optLong("ovUntil") + 5_000L)
            snap.put("wake", wake)
            snap.put("wearT", nextWearTs(System.currentTimeMillis()))

            p.state = st
            p.snap = snap
            snap
        }
        WearSync.push(ctx, snap) // плитка на годиннику (поза lock, щоб не блокувати ручні команди)
        return snap
    }

    private fun alert(ctx: Context, p: Prefs, st: JSONObject, key: String, err: String, id: Int, title: String, okText: String) {
        val prev = st.optString(key)
        if (err == prev) return
        st.put(key, err)
        if (err.isNotEmpty()) {
            p.addLog("$title: $err")
            Notify.post(ctx, Notify.CH_ALERTS, id, title, err)
        } else {
            p.addLog(okText)
            Notify.cancel(ctx, id)
        }
    }

    /** Короткий текст для постійного сповіщення сервісу. */
    fun summary(s: JSONObject): String {
        val parts = mutableListOf<String>()
        if (s.has("soc")) parts.add("SoC ${s.optDouble("soc").toInt()}%")
        if (s.has("island")) parts.add(if (s.optBoolean("island")) "без мережі" else "мережа є")
        parts.add(when { !s.has("plugOn") -> "бойлер: ?"; s.optBoolean("plugOn") -> "бойлер увімк."; else -> "бойлер вимк." })
        if (s.has("ovOn")) parts.add("вручну до ${hm(s.optLong("ovUntil"))}")
        return parts.joinToString(" · ")
    }

    /** Ручний режим з екрана або годинника: [on] на [hours] год, null – скасувати. Одразу перемикає розетку й оновлює знімок. */
    fun manual(ctx: Context, on: Boolean?, hours: Int) {
        val snap = synchronized(lock) {
            val p = Prefs(ctx)
            val st = p.state
            val snap = p.snap
            val now = System.currentTimeMillis()
            if (on == null) {
                st.remove("ovOn"); st.remove("ovUntil")
                snap.remove("ovOn"); snap.remove("ovUntil")
                snap.put("at", now).put("wearT", nextWearTs(now))
                p.addLog("Ручний режим скасовано")
            } else {
                val until = now + hours * 3600_000L
                st.put("ovOn", on).put("ovUntil", until)
                p.addLog((if (on) "Увімкнено" else "Вимкнено") + " вручну до ${hm(until)}")
                val r = Plug.set(ctx, on)
                val doneAt = System.currentTimeMillis()
                snap.put("at", doneAt)
                    .put("wearT", nextWearTs(doneAt))
                    .put("ovOn", on)
                    .put("ovUntil", until)
                if (r.error == null) {
                    val actualOn = r.on ?: on
                    st.put("lastCmd", actualOn).put("lastCmdAt", doneAt).put("plugSeenAt", doneAt)
                    snap.put("plugOn", actualOn)
                        .put("plugErr", "")
                        .put("via", r.via)
                        .put("reason", "Ручний режим до ${hm(until)}")
                    r.powerW?.takeIf { it.isFinite() }?.let { snap.put("powerW", it) }
                } else {
                    snap.put("plugErr", r.error)
                    p.addLog("Не вдалося перемкнути: ${r.error}")
                }
            }
            p.state = st
            p.snap = snap
            if (p.controller && ControlService.running != null) Notify.updateService(ctx, summary(snap))
            snap
        }
        WearSync.push(ctx, snap)
    }
}
