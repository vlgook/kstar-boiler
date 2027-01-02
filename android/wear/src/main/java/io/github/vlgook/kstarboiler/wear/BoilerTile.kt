package io.github.vlgook.kstarboiler.wear

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.Colors
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Плитка: заряд і мережа, стан бойлера, причина рішення; кнопка-перемикач (ручний режим) і «Авто».
 * Дані приходять з телефона; натискання надсилає команду на телефон, той перемикає розетку й повертає новий стан.
 */
class BoilerTile : TileService() {

    private fun <T> immediate(value: T): ListenableFuture<T> =
        CallbackToFutureAdapter.getFuture { c -> c.set(value); "immediate" }

    override fun onTileRequest(req: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val layout = layout(Link.status(this), req.deviceConfiguration)
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RES_VERSION)
            .setFreshnessIntervalMillis(5 * 60_000L)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout))
            .build()
        return immediate(tile)
    }

    override fun onTileResourcesRequest(req: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        immediate(ResourceBuilders.Resources.Builder().setVersion(RES_VERSION).build())

    /** Плитку відкрили: підтягуємо останній кеш Data Layer і просимо телефон про свіжий стан. */
    override fun onTileEnterEvent(req: EventBuilders.TileEnterEvent) {
        Link.pullCached(this)
        Link.send(this, "refresh")
    }

    private fun layout(s: JSONObject, dev: DeviceParameters): LayoutElementBuilders.LayoutElement {
        val c = Colors.DEFAULT
        val has = s.has("at")
        val soc = s.optInt("soc", -1)
        val plug = s.optInt("plug", -1)
        val pending = Link.pending(this).let { it > 0 && System.currentTimeMillis() - it < 60_000L }
        val sendErr = Link.sendError(this)

        val top = when {
            !has -> "Немає даних"
            soc < 0 -> "SoC — · " + (if (s.optBoolean("island")) "від АКБ" else "мережа ?")
            else -> "$soc% · " + (if (s.optBoolean("island")) "від АКБ" else "мережа є")
        }
        val boiler = when {
            pending -> "Надсилаю…"
            plug == 1 -> "Бойлер увімк."
            plug == 0 -> "Бойлер вимк."
            else -> "Бойлер: ?"
        }
        val reason = when {
            sendErr.isNotEmpty() -> sendErr
            !has -> "відкрийте застосунок на телефоні"
            else -> listOf(s.optString("reason"), hm(s.optLong("at"))).filter { it.isNotEmpty() }.joinToString(" · ")
        }

        val content = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(
                Text.Builder(this, boiler)
                    .setTypography(Typography.TYPOGRAPHY_TITLE2)
                    .setColor(argb(if (plug == 1) c.primary else c.onSurface))
                    .build()
            )
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(2f)).build())
            .addContent(
                Text.Builder(this, reason)
                    .setTypography(Typography.TYPOGRAPHY_CAPTION2)
                    .setColor(argb(c.onSurface))
                    .setMaxLines(2)
                    .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                    .build()
            )
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(6f)).build())
            .addContent(buttons(s, plug, dev))
            .build()

        return PrimaryLayout.Builder(dev)
            .setPrimaryLabelTextContent(
                Text.Builder(this, top).setTypography(Typography.TYPOGRAPHY_CAPTION1).setColor(argb(c.primary)).build()
            )
            .setContent(content)
            .build()
    }

    /**
     * Ряд із двох компактних кнопок: дія, протилежна поточному стану бойлера (ручний режим), і «Авто».
     * Велику кнопку в нижньому слоті не використовуємо: на круглому екрані її обрізає край.
     */
    private fun buttons(s: JSONObject, plug: Int, dev: DeviceParameters): LayoutElementBuilders.LayoutElement {
        val c = Colors.DEFAULT
        val toggleOn = plug != 1
        val toggle = CompactChip.Builder(this, if (toggleOn) "Увімкнути" else "Вимкнути", click(if (toggleOn) "on" else "off"), dev)
            .setChipColors(ChipColors.primaryChipColors(c))
            .build()
        val auto = CompactChip.Builder(this, if (s.optBoolean("ov")) "Авто" else "Авто ✓", click("auto"), dev)
            .setChipColors(ChipColors.secondaryChipColors(c))
            .build()
        return LayoutElementBuilders.Row.Builder()
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(toggle)
            .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(6f)).build())
            .addContent(auto)
            .build()
    }

    /** Натискання запускає невидиму CmdActivity з командою: одна дія – одна команда, без повторів при автооновленні. */
    private fun click(id: String) = ModifiersBuilders.Clickable.Builder()
        .setId(id)
        .setOnClick(
            ActionBuilders.LaunchAction.Builder()
                .setAndroidActivity(
                    ActionBuilders.AndroidActivity.Builder()
                        .setPackageName(packageName)
                        .setClassName(CmdActivity::class.java.name)
                        .addKeyToExtraMapping("cmd", ActionBuilders.AndroidStringExtra.Builder().setValue(id).build())
                        .build()
                )
                .build()
        )
        .build()

    private fun hm(ms: Long) = if (ms <= 0) "" else
        DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms))

    companion object { const val RES_VERSION = "1" }
}
