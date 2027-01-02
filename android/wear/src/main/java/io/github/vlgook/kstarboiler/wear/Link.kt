package io.github.vlgook.kstarboiler.wear

import android.content.Context
import androidx.wear.tiles.TileService
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Останній стан від телефона і відправлення команд на телефон. */
object Link {
    const val STATUS_PATH = "/boiler/status"
    const val CMD_PATH = "/boiler/cmd"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tile", Context.MODE_PRIVATE)

    fun status(ctx: Context): JSONObject =
        try { JSONObject(prefs(ctx).getString("json", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    fun saveStatus(ctx: Context, json: String) {
        prefs(ctx).edit().putString("json", json).putLong("pending", 0).putString("sendErr", "").apply()
        TileService.getUpdater(ctx).requestUpdate(BoilerTile::class.java)
    }

    /** Мітка «команду надіслано, чекаю новий стан» – знімається, коли приходить стан. */
    fun pending(ctx: Context): Long = prefs(ctx).getLong("pending", 0)
    fun sendError(ctx: Context): String = prefs(ctx).getString("sendErr", "") ?: ""

    /** Надсилає команду на всі підключені телефони (у фоні, до 10 с). */
    fun send(ctx: Context, cmd: String) {
        val app = ctx.applicationContext
        if (cmd != "refresh") prefs(app).edit().putLong("pending", System.currentTimeMillis()).putString("sendErr", "").apply()
        Thread {
            val err = try {
                val nodes = Tasks.await(Wearable.getNodeClient(app).connectedNodes, 10, TimeUnit.SECONDS)
                if (nodes.isEmpty()) "телефон не на зв'язку"
                else {
                    nodes.forEach { Tasks.await(Wearable.getMessageClient(app).sendMessage(it.id, CMD_PATH, cmd.toByteArray()), 10, TimeUnit.SECONDS) }
                    ""
                }
            } catch (e: Exception) { "телефон не на зв'язку" }
            if (err.isNotEmpty() && cmd != "refresh") {
                prefs(app).edit().putLong("pending", 0).putString("sendErr", err).apply()
                TileService.getUpdater(app).requestUpdate(BoilerTile::class.java)
            }
        }.start()
    }
}
