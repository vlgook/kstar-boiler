package io.github.vlgook.kstarboiler

import android.content.Context
import android.os.PowerManager
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Зв'язок із плиткою на годиннику (Wear OS Data Layer).
 * Телефон після кожного циклу й ручної команди надсилає короткий знімок стану в /boiler/status
 * (повідомленням для миттєвого оновлення + Data Layer як постійний кеш),
 * годинник надсилає команди в /boiler/cmd: on, off (ручний режим), auto (повернути правила), refresh.
 */
class WearSync : WearableListenerService() {

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != CMD_PATH) return
        val cmd = String(event.data, Charsets.UTF_8)
        val ctx = applicationContext
        val wl = ctx.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kstarboiler:wear")?.apply { acquire(60_000L) }
        Thread {
            try {
                val p = Prefs(ctx)
                if (cmd == "on" || cmd == "off" || cmd == "auto") {
                    p.addLog("Команда з годинника: " + when (cmd) { "on" -> "увімкнути"; "off" -> "вимкнути"; else -> "повернути автоматику" })
                }
                when (cmd) {
                    "on" -> Engine.manual(ctx, true, p.overrideH)
                    "off" -> Engine.manual(ctx, false, p.overrideH)
                    "auto" -> Engine.manual(ctx, null, p.overrideH)
                }
                // свіжий цикл: оновить SoC/графік і надішле повний стан на годинник
                val svc = ControlService.running
                if (p.controller && svc != null) {
                    svc.tick()
                } else {
                    val act = p.controller && cmd != "refresh"
                    val snap = Engine.cycle(ctx, act)
                    if (act) ControlService.scheduleAlarm(ctx, snap.optLong("wake", System.currentTimeMillis() + 3 * 60_000L))
                }
            } catch (e: Exception) {
                push(ctx, Prefs(ctx).snap)
            } finally {
                if (wl?.isHeld == true) wl.release()
            }
        }.start()
    }

    companion object {
        const val STATUS_PATH = "/boiler/status"
        const val CMD_PATH = "/boiler/cmd"

        /** Короткий стан для годинника. Помилки Data Layer (немає годинника чи сервісів Google) ігноруються. */
        fun push(ctx: Context, s: JSONObject) {
            try {
                val app = ctx.applicationContext
                val ts = s.optLong("wearT", 0L).let { if (it > 0L) it else System.currentTimeMillis() }
                val soc = if (s.has("soc")) s.optDouble("soc", Double.NaN) else Double.NaN
                val w = JSONObject()
                    .put("at", s.optLong("at"))
                    .put("t", ts)
                    .put("soc", if (soc.isFinite()) soc.toInt() else -1)
                    .put("island", s.optBoolean("island"))
                    .put("dataOk", s.optBoolean("dataOk"))
                    .put("plug", if (s.has("plugOn")) (if (s.optBoolean("plugOn")) 1 else 0) else -1)
                    .put("ov", s.has("ovOn"))
                    .put("ovUntil", s.optLong("ovUntil"))
                    .put("reason", short(s))
                val json = w.toString()
                // 1. Миттєва доставка повідомленням (без затримок синхронізації Data Layer)
                try {
                    val nodes = Tasks.await(Wearable.getNodeClient(app).connectedNodes, 5, TimeUnit.SECONDS)
                    if (nodes.isNotEmpty()) {
                        val payload = json.toByteArray(Charsets.UTF_8)
                        for (node in nodes) {
                            try {
                                Tasks.await(Wearable.getMessageClient(app).sendMessage(node.id, STATUS_PATH, payload), 5, TimeUnit.SECONDS)
                            } catch (e: Exception) {}
                        }
                    }
                } catch (e: Throwable) {}
                // 2. Постійний знімок у Data Layer (переживає сон годинника й перезапуск)
                val req = PutDataMapRequest.create(STATUS_PATH).apply {
                    dataMap.putString("json", json)
                    dataMap.putLong("t", ts) // щоб годинник отримав оновлення, навіть якщо стан не змінився
                }.asPutDataRequest().setUrgent()
                Tasks.await(Wearable.getDataClient(app).putDataItem(req), 5, TimeUnit.SECONDS)
            } catch (e: Throwable) {}
        }

        /** Причина рішення в кілька слів, щоб умістилася на круглому екрані. */
        fun short(s: JSONObject): String {
            val err = s.optString("ksErr").ifEmpty { s.optString("plugErr") }
            if (err.isNotEmpty()) return if (s.optString("ksErr").isNotEmpty()) "немає даних KSTAR" else "розетка не відповідає"
            if (s.has("ovOn")) return "вручну до ${Engine.hm(s.optLong("ovUntil"))}"
            val r = s.optString("reason")
            Regex("пауза ще (\\d+) хв").find(r)?.let { return "пауза ще ${it.groupValues[1]} хв" }
            Regex("За (\\d+) хв мережа").find(r)?.let { return "мережа за ${it.groupValues[1]} хв" }
            if (r.contains("запізнюється")) return "чекаю мережу"
            Regex("чекаю (\\d+)%").find(r)?.let { return "чекаю ${it.groupValues[1]}%" }
            if (r.contains("лишаю ввімкненим")) return "між порогами"
            Regex("≥ (\\d+)%").find(r)?.let { return "SoC ≥ ${it.groupValues[1]}%" }
            Regex("≤ (\\d+)%").find(r)?.let { return "SoC ≤ ${it.groupValues[1]}%" }
            if (r.contains("Немає свіжих даних")) return "немає даних KSTAR"
            return if (r.length > 28) r.take(27) + "…" else r
        }
    }
}
