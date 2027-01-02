package io.github.vlgook.kstarboiler

import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Локальне керування розеткою Tuya в домашній Wi-Fi, TCP 6668, без хмари.
 * Протоколи 3.3 (AES-ECB + CRC32), 3.4 (сесійний ключ, AES-ECB + HMAC-SHA256), 3.5 (сесійний ключ, AES-GCM, кадри 0x6699).
 * Формат кадрів і порядок узгодження ключа – як у бібліотеці tinytuya.
 */
class TuyaLocal(
    private val devId: String,
    localKey: String,
    private val ip: String,
    private val ver: String,   // "3.3" | "3.4" | "3.5"
    private val dp: String = "1"
) {
    class KeyException(msg: String) : Exception(msg)

    private val realKey = localKey.toByteArray(Charsets.UTF_8)
    private var key = realKey
    private var seq = 1
    private val rnd = SecureRandom()

    init {
        require(realKey.size == 16) { "local_key має бути 16 символів" }
        require(ver == "3.3" || ver == "3.4" || ver == "3.5") { "Непідтримувана версія протоколу $ver" }
    }

    private class Frame(val cmd: Int, val payload: ByteArray, val ret: Int = 0)

    /** Стан реле (DP [dp]) або null, якщо розетка не повідомила його. */
    fun status(): Boolean? = session { out, inp ->
        if (ver == "3.3") {
            val q = JSONObject().put("gwId", devId).put("devId", devId).put("uid", devId).put("t", now().toString()).toString()
            send(out, DP_QUERY, q)
            val r = collect(inp, 4000, stopOnDps = true)
            if (r.text.contains("data unvalid")) {
                // так звані device22: стан запитується командою CONTROL_NEW із переліком DP
                val q2 = JSONObject().put("devId", devId).put("uid", devId).put("t", now().toString())
                    .put("dps", JSONObject().put(dp, JSONObject.NULL)).toString()
                send(out, CONTROL_NEW, q2)
                collect(inp, 4000, stopOnDps = true).value
            } else r.value
        } else {
            send(out, DP_QUERY_NEW, "{}")
            collect(inp, 4000, stopOnDps = true).value
        }
    }

    /** Перемикає реле. Повертає стан, який підтвердила розетка, або [on], якщо прийшло лише підтвердження команди. */
    fun set(on: Boolean): Boolean? = session { out, inp ->
        if (ver == "3.3") {
            val q = JSONObject().put("devId", devId).put("uid", devId).put("t", now().toString())
                .put("dps", JSONObject().put(dp, on)).toString()
            send(out, CONTROL, q)
        } else {
            val q = JSONObject().put("protocol", 5).put("t", now())
                .put("data", JSONObject().put("dps", JSONObject().put(dp, on))).toString()
            send(out, CONTROL_NEW, q)
        }
        val r = collect(inp, 4000, stopOnDps = true)
        r.value ?: if (r.acked) on else null
    }

    // ---------------- з'єднання й сесія ----------------

    private fun <T> session(block: (OutputStream, DataInputStream) -> T): T {
        return Socket().use { s ->
            s.connect(InetSocketAddress(ip, 6668), 3000)
            s.soTimeout = 4000
            s.tcpNoDelay = true
            val out = s.getOutputStream()
            val inp = DataInputStream(s.getInputStream())
            key = realKey
            seq = 1
            if (ver != "3.3") negotiate(out, inp)
            block(out, inp)
        }
    }

    /** Узгодження сесійного ключа (3.4 / 3.5). */
    private fun negotiate(out: OutputStream, inp: DataInputStream) {
        val local = ByteArray(16).also { rnd.nextBytes(it) }
        out.write(encode(SESS_KEY_NEG_START, local)); out.flush()
        var f: Frame
        val until = System.currentTimeMillis() + 5000
        do { f = readFrame(inp) } while (f.cmd != SESS_KEY_NEG_RESP && System.currentTimeMillis() < until)
        if (f.cmd != SESS_KEY_NEG_RESP) throw Exception("Tuya: розетка не відповіла на узгодження ключа")
        val p = if (ver == "3.4") ecbDecrypt(realKey, f.payload, unpad = f.payload.size > 48) else f.payload
        if (p.size < 48) throw KeyException("Tuya: неочікувана відповідь узгодження (${p.size} байт) – перевірте local_key і версію")
        val remote = p.copyOfRange(0, 16)
        if (!MessageDigest.isEqual(hmac(realKey, local), p.copyOfRange(16, 48))) throw KeyException("Tuya: local_key не підходить")
        out.write(encode(SESS_KEY_NEG_FINISH, hmac(realKey, remote))); out.flush()
        val x = ByteArray(16) { (local[it].toInt() xor remote[it].toInt()).toByte() }
        key = if (ver == "3.4") ecbEncrypt(realKey, x, pad = false)
              else gcmEncrypt(realKey, local.copyOfRange(0, 12), null, x).copyOfRange(0, 16)
    }

    private fun send(out: OutputStream, cmd: Int, json: String) {
        out.write(encode(cmd, json.toByteArray(Charsets.UTF_8))); out.flush()
    }

    private class Collected(val value: Boolean?, val acked: Boolean, val text: String)

    /** Читає кадри до [ms] мс: шукає значення DP у будь-якій відповіді (STATUS, DP_QUERY, CONTROL). */
    private fun collect(inp: DataInputStream, ms: Long, stopOnDps: Boolean): Collected {
        val until = System.currentTimeMillis() + ms
        var acked = false
        val all = StringBuilder()
        while (System.currentTimeMillis() < until) {
            val f = try { readFrame(inp) } catch (e: SocketTimeoutException) { break } catch (e: EOFException) { break }
            if ((f.cmd == CONTROL || f.cmd == CONTROL_NEW) && f.ret == 0) acked = true
            val txt = decodePayload(f.payload) ?: continue
            all.append(txt).append('\n')
            val v = dpValue(txt, dp)
            if (v != null && stopOnDps) return Collected(v, true, all.toString())
        }
        return Collected(null, acked, all.toString())
    }

    // ---------------- кадри ----------------

    private fun encode(cmd: Int, raw: ByteArray): ByteArray {
        val withHeader = cmd !in NO_HEADER
        return when (ver) {
            "3.3" -> {
                var p = ecbEncrypt(key, raw)
                if (withHeader) p = header("3.3") + p
                pack55(cmd, p, null)
            }
            "3.4" -> {
                val plain = if (withHeader) header("3.4") + raw else raw
                pack55(cmd, ecbEncrypt(key, plain), key)
            }
            else -> {
                val plain = if (withHeader) header("3.5") + raw else raw
                pack66(cmd, plain, key)
            }
        }
    }

    private fun header(v: String) = v.toByteArray() + ByteArray(12)

    private fun pack55(cmd: Int, payload: ByteArray, hmacKey: ByteArray?): ByteArray {
        val tail = if (hmacKey != null) 32 + 4 else 4 + 4
        val head = ByteBuffer.allocate(16).putInt(0x55AA).putInt(seq++).putInt(cmd).putInt(payload.size + tail).array()
        val data = head + payload
        val check = if (hmacKey != null) hmac(hmacKey, data)
                    else ByteBuffer.allocate(4).putInt(CRC32().apply { update(data) }.value.toInt()).array()
        return data + check + ByteBuffer.allocate(4).putInt(0xAA55).array()
    }

    private fun pack66(cmd: Int, raw: ByteArray, k: ByteArray): ByteArray {
        val len = 12 + raw.size + 16
        val head = ByteBuffer.allocate(18).putInt(0x6699).putShort(0).putInt(seq++).putInt(cmd).putInt(len).array()
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val enc = gcmEncrypt(k, iv, head.copyOfRange(4, 18), raw)
        return head + iv + enc + ByteBuffer.allocate(4).putInt(0x9966).array()
    }

    /** Читає один кадр; повертає команду й корисне навантаження без коду повернення (як tinytuya). */
    private fun readFrame(inp: DataInputStream): Frame {
        // шукаємо префікс 000055AA або 00006699
        var w = 0
        while (true) {
            w = (w shl 8) or inp.readUnsignedByte()
            if (w == 0x55AA || w == 0x6699) break
        }
        if (w == 0x55AA) {
            inp.readInt() // номер послідовності
            val cmd = inp.readInt(); val len = inp.readInt()
            if (len < 8 || len > 0x10000) throw Exception("Tuya: пошкоджений кадр")
            val body = ByteArray(len).also { inp.readFully(it) }
            val tail = if (ver == "3.3") 8 else 36
            if (len < tail) return Frame(cmd, ByteArray(0))
            var payload = body.copyOfRange(0, len - tail)
            var ret = 0
            if (payload.size >= 4) {
                ret = ByteBuffer.wrap(payload, 0, 4).int
                payload = payload.copyOfRange(4, payload.size) // код повернення
            }
            return Frame(cmd, payload, ret)
        } else {
            val hdr = ByteArray(14).also { inp.readFully(it) }   // unknown(2) seq(4) cmd(4) len(4)
            val bb = ByteBuffer.wrap(hdr)
            bb.short; bb.int
            val cmd = bb.int; val len = bb.int
            if (len < 28 || len > 0x10000) throw Exception("Tuya: пошкоджений кадр")
            val body = ByteArray(len + 4).also { inp.readFully(it) }  // iv + шифротекст + тег + суфікс
            val iv = body.copyOfRange(0, 12)
            val enc = body.copyOfRange(12, len)
            val k = if (cmd == SESS_KEY_NEG_RESP) realKey else key
            var raw = gcmDecrypt(k, iv, hdr, enc)
            var ret = 0
            if (raw.size >= 4) {
                ret = ByteBuffer.wrap(raw, 0, 4).int
                raw = raw.copyOfRange(4, raw.size)
            }
            return Frame(cmd, raw, ret)
        }
    }

    /** Розшифровує навантаження відповіді у текст JSON (або null, якщо там порожньо). */
    private fun decodePayload(p0: ByteArray): String? {
        var p = p0
        if (p.isEmpty()) return null
        when (ver) {
            "3.3" -> {
                if (startsWith(p, "3.3")) p = p.copyOfRange(15, p.size)
                if (p.isEmpty()) return null
                if (p[0] != '{'.code.toByte()) p = try { ecbDecrypt(key, p) } catch (e: Exception) { return null }
            }
            "3.4" -> {
                p = try { ecbDecrypt(key, p) } catch (e: Exception) { return null }
                if (startsWith(p, "3.4")) p = p.copyOfRange(15, p.size)
            }
            else -> { if (startsWith(p, "3.5")) p = p.copyOfRange(15, p.size) }
        }
        val s = String(p, Charsets.UTF_8)
        val a = s.indexOf('{'); val b = s.lastIndexOf('}')
        return if (a >= 0 && b > a) s.substring(a, b + 1) else if (s.contains("unvalid")) s else null
    }

    private fun startsWith(p: ByteArray, v: String) = p.size >= 15 && String(p, 0, 3, Charsets.ISO_8859_1) == v

    private fun now() = System.currentTimeMillis() / 1000

    companion object {
        const val SESS_KEY_NEG_START = 3
        const val SESS_KEY_NEG_RESP = 4
        const val SESS_KEY_NEG_FINISH = 5
        const val CONTROL = 7
        const val STATUS = 8
        const val HEART_BEAT = 9
        const val DP_QUERY = 10
        const val CONTROL_NEW = 13
        const val DP_QUERY_NEW = 16
        const val UPDATEDPS = 18
        private val NO_HEADER = setOf(DP_QUERY, DP_QUERY_NEW, UPDATEDPS, HEART_BEAT, SESS_KEY_NEG_START, SESS_KEY_NEG_RESP, SESS_KEY_NEG_FINISH)

        /** Значення DP з відповіді: {"dps":{"1":true}} або {"data":{"dps":{"1":true}}}. */
        fun dpValue(json: String, dp: String): Boolean? = try {
            val j = JSONObject(json)
            val dps = j.optJSONObject("dps") ?: j.optJSONObject("data")?.optJSONObject("dps")
            if (dps != null && dps.has(dp) && dps.get(dp) is Boolean) dps.getBoolean(dp) else null
        } catch (e: Exception) { null }

        // ---------------- криптографія ----------------

        fun hmac(k: ByteArray, d: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(k, "HmacSHA256")) }.doFinal(d)

        fun ecbEncrypt(k: ByteArray, d: ByteArray, pad: Boolean = true): ByteArray {
            val data = if (pad) { val n = 16 - d.size % 16; d + ByteArray(n) { n.toByte() } } else d
            return Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES")) }.doFinal(data)
        }

        fun ecbDecrypt(k: ByteArray, d: ByteArray, unpad: Boolean = true): ByteArray {
            val n = d.size - d.size % 16
            if (n == 0) return ByteArray(0)
            val p = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES")) }.doFinal(d, 0, n)
            if (!unpad) return p
            val pad = p.last().toInt() and 0xFF
            return if (pad in 1..16 && p.size >= pad && (p.size - pad until p.size).all { (p[it].toInt() and 0xFF) == pad }) p.copyOfRange(0, p.size - pad) else p
        }

        fun gcmEncrypt(k: ByteArray, iv: ByteArray, aad: ByteArray?, d: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
            if (aad != null) c.updateAAD(aad)
            return c.doFinal(d) // шифротекст + тег 16 байт
        }

        fun gcmDecrypt(k: ByteArray, iv: ByteArray, aad: ByteArray?, encWithTag: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
            if (aad != null) c.updateAAD(aad)
            return c.doFinal(encWithTag)
        }

        // ---------------- пошук у мережі ----------------

        private val UDP_KEY: ByteArray = MessageDigest.getInstance("MD5").digest("yGAdlopoPVldABfn".toByteArray())

        data class Found(val id: String, val ip: String, val version: String)

        /**
         * Слухає UDP-оголошення розеток (порти 6667, 6666 і 7000) до [ms] мс; повертає ту, що має [devId].
         * Розетки надсилають оголошення приблизно раз на 5 с.
         */
        fun discover(devId: String, ms: Long = 7000): Found? {
            val res = arrayOfNulls<Found>(1)
            val socks = listOf(6667, 6666, 7000).mapNotNull { port ->
                try { DatagramSocket(null).apply { reuseAddress = true; broadcast = true; soTimeout = 500; bind(InetSocketAddress(port)) } } catch (e: Exception) { null }
            }
            if (socks.isEmpty()) return null
            try {
                val until = System.currentTimeMillis() + ms
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < until && res[0] == null) {
                    for (s in socks) {
                        val pk = DatagramPacket(buf, buf.size)
                        try { s.receive(pk) } catch (e: SocketTimeoutException) { continue }
                        val txt = decodeUdp(buf.copyOfRange(0, pk.length)) ?: continue
                        val j = try { JSONObject(txt) } catch (e: Exception) { continue }
                        val id = j.optString("gwId").ifEmpty { j.optString("devId") }
                        if (id == devId) {
                            res[0] = Found(id, j.optString("ip").ifEmpty { pk.address.hostAddress ?: "" }, j.optString("version"))
                            break
                        }
                    }
                }
            } finally { socks.forEach { try { it.close() } catch (e: Exception) {} } }
            return res[0]
        }

        private fun decodeUdp(m: ByteArray): String? = try {
            val bb = ByteBuffer.wrap(m)
            val prefix = if (m.size >= 4) bb.getInt(0) else 0
            val bytes: ByteArray = when (prefix) {
                0x55AA -> {
                    val len = bb.getInt(12)
                    var p = m.copyOfRange(16, 16 + len - 8)
                    if (p.size >= 4) p = p.copyOfRange(4, p.size)
                    if (p.isNotEmpty() && p[0] == '{'.code.toByte()) p else ecbDecrypt(UDP_KEY, p)
                }
                0x6699 -> {
                    val len = bb.getInt(14)
                    var p = gcmDecrypt(UDP_KEY, m.copyOfRange(18, 30), m.copyOfRange(4, 18), m.copyOfRange(30, 18 + len))
                    if (p.size > 4 && p[0] != '{'.code.toByte() && p[4] == '{'.code.toByte()) p = p.copyOfRange(4, p.size)
                    p
                }
                else -> ecbDecrypt(UDP_KEY, m)
            }
            String(bytes, Charsets.UTF_8).trimEnd('\u0000').let { s -> s.substring(s.indexOf('{').coerceAtLeast(0)) }
        } catch (e: Exception) { null }
    }
}
