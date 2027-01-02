package io.github.vlgook.kstarboiler.wear

import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/** Приймає знімок стану від телефона (повідомленням або через Data Layer) й оновлює плитку. */
class StatusListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != Link.STATUS_PATH) return
        val json = String(event.data, Charsets.UTF_8)
        if (json.isNotEmpty()) Link.saveStatus(this, json)
    }

    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            if (e.type != DataEvent.TYPE_CHANGED || e.dataItem.uri.path != Link.STATUS_PATH) continue
            val json = DataMapItem.fromDataItem(e.dataItem).dataMap.getString("json") ?: continue
            Link.saveStatus(this, json)
        }
    }
}
