package io.github.vlgook.kstarboiler.wear

import android.content.Context
import androidx.wear.tiles.TileService
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Останній стан від телефона і відправлення команд на телефон. */
object Link {
    const val STATUS_PATH = "/boiler/status"
    const val CMD_PATH = "/boiler/cmd"

    private const val STALE_WINDOW_MS = 60_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tile", Context.MODE_PRIVATE)

    fun status(ctx: Context): JSONObject =
        try { JSONObject(prefs(ctx).getString("json", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    /**
     * Вирішує, чи приймати вхідний знімок стану (захист від запізнілих пакетів із Data Layer
     * або попереднього refresh-циклу та дублікатів між MessageClient і DataClient).
     */
    internal fun isStale(savedTs: Long, incomingTs: Long): Boolean =
        incomingTs > 0L && savedTs > 0L && incomingTs < savedTs && (savedTs - incomingTs) < STALE_WINDOW_MS

    internal fun isDuplicate(savedTs: Long, savedJson: String, incomingTs: Long, incomingJson: String): Boolean =
        incomingJson == savedJson && (incomingTs == savedTs || incomingTs <= 0L)

    @Synchronized
    fun saveStatus(ctx: Context, json: String, clearPending: Boolean = true) {
        val parsed = try { JSONObject(json) } catch (e: Exception) { return }
        val incomingTs = parsed.optLong("t", 0L).let { if (it > 0L) it else parsed.optLong("at", 0L) }
        val sp = prefs(ctx)
        val savedTs = sp.getLong("ts", 0L)
        val savedJson = sp.getString("json", "") ?: ""
        if (isStale(savedTs, incomingTs)) return
        val dup = isDuplicate(savedTs, savedJson, incomingTs, json)
        val hasPendingOrErr = sp.getLong("pending", 0L) != 0L || !(sp.getString("sendErr", "").isNullOrEmpty())
        if (dup && (!clearPending || !hasPendingOrErr)) return

        val ed = sp.edit().putString("json", json)
        if (incomingTs > 0L) ed.putLong("ts", incomingTs)
        if (clearPending) ed.putLong("pending", 0L).putString("sendErr", "")
        ed.commit()
        TileService.getUpdater(ctx).requestUpdate(BoilerTile::class.java)
    }

    /** Читає останній кешований знімок із Wear Data Layer на випадок, якщо DATA_CHANGED було пропущено. */
    fun pullCached(ctx: Context) {
        val app = ctx.applicationContext
        Thread {
            try {
                val items = Tasks.await(Wearable.getDataClient(app).dataItems, 5, TimeUnit.SECONDS)
                try {
                    for (item in items) {
                        if (item.uri.path != STATUS_PATH) continue
                        val json = DataMapItem.fromDataItem(item).dataMap.getString("json") ?: continue
                        saveStatus(app, json, clearPending = false)
                    }
                } finally {
                    items.release()
                }
            } catch (e: Exception) {}
        }.start()
    }

    /** Мітка «команду надіслано, чекаю новий стан» – знімається, коли приходить стан. */
    fun pending(ctx: Context): Long = prefs(ctx).getLong("pending", 0)
    fun sendError(ctx: Context): String = prefs(ctx).getString("sendErr", "") ?: ""

    /** Надсилає команду на всі підключені телефони (у фоні, до 10 с). */
    fun send(ctx: Context, cmd: String) {
        val app = ctx.applicationContext
        val sentAt = System.currentTimeMillis()
        if (cmd != "refresh") prefs(app).edit().putLong("pending", sentAt).putString("sendErr", "").apply()
        Thread {
            val err = try {
                val nodes = Tasks.await(Wearable.getNodeClient(app).connectedNodes, 10, TimeUnit.SECONDS)
                if (nodes.isEmpty()) "телефон не на зв'язку"
                else {
                    var sent = 0
                    val payload = cmd.toByteArray(Charsets.UTF_8)
                    for (node in nodes) {
                        try {
                            Tasks.await(Wearable.getMessageClient(app).sendMessage(node.id, CMD_PATH, payload), 10, TimeUnit.SECONDS)
                            sent++
                        } catch (e: Exception) {}
                    }
                    if (sent > 0) "" else "телефон не на зв'язку"
                }
            } catch (e: Exception) { "телефон не на зв'язку" }
            if (err.isNotEmpty() && cmd != "refresh" && prefs(app).getLong("pending", 0) == sentAt) {
                prefs(app).edit().putLong("pending", 0).putString("sendErr", err).apply()
                TileService.getUpdater(app).requestUpdate(BoilerTile::class.java)
            }
        }.start()
    }
}
