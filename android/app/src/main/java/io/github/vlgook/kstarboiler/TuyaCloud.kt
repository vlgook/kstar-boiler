package io.github.vlgook.kstarboiler

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Хмара Tuya (OpenAPI, проєкт на iot.tuya.com з прив'язаним акаунтом Smart Life).
 * Підпис запитів – HMAC-SHA256 за схемою 2021 року: client_id + токен + t + nonce + рядок запиту.
 */
class TuyaCloud(private val prefs: Prefs) {
    class CloudException(val code: Int, msg: String) : Exception(msg)

    // запити з токеном і підписом ідуть лише на дата-центри Tuya зі списку, хоч би що лежало в налаштуваннях
    private val host get() = prefs.tuyaHost.takeIf { h -> HOSTS.any { it.first == h } } ?: HOSTS[0].first
    private val id get() = prefs.tuyaId
    private val secret get() = prefs.tuyaSecret

    val configured get() = id.isNotEmpty() && secret.isNotEmpty()

    data class Device(val id: String, val name: String, val localKey: String, val online: Boolean, val product: String)
    data class Status(val on: Boolean?, val code: String, val powerW: Double?)

    private fun encPath(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")

    /** Усі пристрої, прив'язані до проєкту (разом із local_key для локального керування). */
    fun devices(): List<Device> {
        val r = request("GET", "/v1.0/iot-01/associated-users/devices", sortedMapOf("size" to "50"), null)
        val arr = (r as? JSONObject)?.optJSONArray("devices") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map {
            Device(it.optString("id"), it.optString("name"), it.optString("local_key"), it.optBoolean("online"), it.optString("product_name"))
        }
    }

    fun status(devId: String): Status {
        val arr = request("GET", "/v1.0/iot-03/devices/${encPath(devId)}/status", null, null) as? JSONArray ?: JSONArray()
        var on: Boolean? = null
        var code = prefs.switchCode
        var power: Double? = null
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        // перемикач: збережений код, інакше перший switch*
        val sw = items.firstOrNull { it.optString("code") == code }
            ?: items.firstOrNull { it.optString("code").startsWith("switch") && it.opt("value") is Boolean }
        if (sw != null) { code = sw.optString("code"); on = sw.optBoolean("value") }
        // cur_power у більшості розеток – десяті частки вата
        items.firstOrNull { it.optString("code") == "cur_power" }?.optDouble("value")?.takeIf { it.isFinite() }?.let { power = it / 10.0 }
        return Status(on, code, power)
    }

    fun set(devId: String, on: Boolean) {
        val body = JSONObject().put("commands", JSONArray().put(JSONObject().put("code", prefs.switchCode).put("value", on))).toString()
        val r = request("POST", "/v1.0/iot-03/devices/${encPath(devId)}/commands", null, body)
        if (r == false) throw CloudException(0, "Tuya: команду не прийнято")
    }

    // ---------------- HTTP і підпис ----------------

    private fun token(force: Boolean = false): String {
        if (!force && prefs.cloudToken.isNotEmpty() && System.currentTimeMillis() < prefs.cloudTokenExp - 60_000) return prefs.cloudToken
        val r = raw("GET", "/v1.0/token", sortedMapOf("grant_type" to "1"), null, null) as? JSONObject
            ?: throw CloudException(0, "Tuya: не вдалося отримати токен")
        val tok = r.optString("access_token")
        if (tok.isEmpty()) throw CloudException(0, "Tuya: порожній токен")
        prefs.cloudToken = tok
        prefs.cloudTokenExp = System.currentTimeMillis() + r.optLong("expire_time", 3600) * 1000
        return tok
    }

    private fun request(method: String, path: String, query: Map<String, String>?, body: String?): Any? = try {
        raw(method, path, query, body, token())
    } catch (e: CloudException) {
        // 1010 – токен недійсний: оновлюємо й повторюємо один раз
        if (e.code == 1010 || e.code == 1011) raw(method, path, query, body, token(true)) else throw e
    }

    private fun raw(method: String, path: String, query: Map<String, String>?, body: String?, tok: String?): Any? {
        if (!configured) throw CloudException(-1, "Tuya: не задано Access ID / Secret")
        val q = query?.entries?.sortedBy { it.key }?.joinToString("&") { "${it.key}=${it.value}" }
        val url = path + (if (q.isNullOrEmpty()) "" else "?$q")
        val t = System.currentTimeMillis().toString()
        val nonce = UUID.randomUUID().toString()
        val sign = sign(id, secret, tok ?: "", t, nonce, method, body ?: "", url)
        val c = URL("https://$host$url").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 10000
        c.readTimeout = 15000
        c.setRequestProperty("client_id", id)
        c.setRequestProperty("sign", sign)
        c.setRequestProperty("t", t)
        c.setRequestProperty("nonce", nonce)
        c.setRequestProperty("sign_method", "HMAC-SHA256")
        if (tok != null) c.setRequestProperty("access_token", tok)
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw CloudException(code, "Tuya HTTP $code")
            val j = JSONObject(text)
            if (!j.optBoolean("success")) {
                val ec = j.optInt("code")
                throw CloudException(ec, "Tuya $ec: ${j.optString("msg")}" + hint(ec))
            }
            return j.opt("result")
        } finally { c.disconnect() }
    }

    private fun hint(code: Int) = when (code) {
        1004 -> " (перевірте Access Secret)"
        1106, 2008 -> " (пристрій не прив'язаний до проєкту: Devices → Link App Account)"
        28841002, 28841101, 28841105 -> " (подовжте підписку IoT Core на iot.tuya.com)"
        else -> ""
    }

    companion object {
        /** Підпис Tuya OpenAPI: HMAC-SHA256(secret, clientId + token + t + nonce + method\nsha256(body)\n\nurl), HEX у верхньому регістрі. */
        fun sign(clientId: String, secret: String, token: String, t: String, nonce: String, method: String, body: String, url: String): String {
            val sha = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            val str = "$method\n$sha\n\n$url"
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256")) }
            return mac.doFinal((clientId + token + t + nonce + str).toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }
        }

        val HOSTS = listOf(
            "openapi.tuyaeu.com" to "Central Europe",
            "openapi-weaz.tuyaeu.com" to "Western Europe",
            "openapi.tuyaus.com" to "Western America",
            "openapi-ueaz.tuyaus.com" to "Eastern America",
            "openapi.tuyain.com" to "India",
            "openapi.tuyacn.com" to "China"
        )
    }
}
