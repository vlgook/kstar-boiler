package io.github.vlgook.kstarboiler.wear

import android.app.Activity
import android.os.Bundle
import androidx.wear.tiles.TileService

/** Невидима активність для кнопок плитки: надсилає команду на телефон, оновлює плитку й одразу закривається. */
class CmdActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cmd = intent?.getStringExtra("cmd")
        if (cmd == "on" || cmd == "off" || cmd == "auto") {
            Link.send(this, cmd)
            TileService.getUpdater(this).requestUpdate(BoilerTile::class.java)
        }
        finish()
    }
}
