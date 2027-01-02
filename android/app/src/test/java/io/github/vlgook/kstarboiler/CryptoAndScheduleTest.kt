package io.github.vlgook.kstarboiler

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Тести криптографії Tuya, підпису OpenAPI та DST-переходів у графіку відключень. */
class CryptoAndScheduleTest {
    private val kyiv: ZoneId = try { ZoneId.of("Europe/Kyiv") } catch (e: Exception) { ZoneId.of("Europe/Kiev") }

    // ---- TuyaCloud.sign ----

    @Test fun `підпис Tuya OpenAPI стабільний і у верхньому регістрі`() {
        val sig1 = TuyaCloud.sign(
            clientId = "test_client_id",
            secret = "test_secret_1234",
            token = "tok_abc",
            t = "1700000000000",
            nonce = "00000000-0000-0000-0000-000000000001",
            method = "GET",
            body = "",
            url = "/v1.0/token?grant_type=1"
        )
        val sig2 = TuyaCloud.sign(
            clientId = "test_client_id",
            secret = "test_secret_1234",
            token = "tok_abc",
            t = "1700000000000",
            nonce = "00000000-0000-0000-0000-000000000001",
            method = "GET",
            body = "",
            url = "/v1.0/token?grant_type=1"
        )
        assertEquals(64, sig1.length)
        assertTrue(sig1.all { it in '0'..'9' || it in 'A'..'F' })
        assertEquals(sig1, sig2)
    }

    // ---- TuyaLocal криптографія ----

    @Test fun `AES-ECB шифрує й розшифровує з PKCS7 і без unpad`() {
        val key = "0123456789abcdef".toByteArray(Charsets.UTF_8)
        val msg = "{\"dps\":{\"1\":true}}".toByteArray(Charsets.UTF_8)
        val enc = TuyaLocal.ecbEncrypt(key, msg, pad = true)
        assertArrayEquals(msg, TuyaLocal.ecbDecrypt(key, enc, unpad = true))

        // 48-байтний незападжений блок із 0x01 у кінці не повинен обрізатися при unpad = false
        val raw48 = ByteArray(48) { it.toByte() }.also { it[47] = 1 }
        val enc48 = TuyaLocal.ecbEncrypt(key, raw48, pad = false)
        assertEquals(48, enc48.size)
        assertArrayEquals(raw48, TuyaLocal.ecbDecrypt(key, enc48, unpad = false))
    }

    @Test fun `AES-GCM з AAD шифрує й розшифровує коректно`() {
        val key = "0123456789abcdef".toByteArray(Charsets.UTF_8)
        val iv = ByteArray(12) { (it + 1).toByte() }
        val aad = ByteArray(14) { (it + 10).toByte() }
        val msg = "{\"protocol\":5,\"data\":{\"dps\":{\"1\":false}}}".toByteArray(Charsets.UTF_8)
        val enc = TuyaLocal.gcmEncrypt(key, iv, aad, msg)
        assertEquals(msg.size + 16, enc.size)
        assertArrayEquals(msg, TuyaLocal.gcmDecrypt(key, iv, aad, enc))
    }

    // ---- Schedule DST та злиття інтервалів ----

    @Test fun `весняний перехід на літній час не зсуває вечірні слоти`() {
        // 2026-03-29 у Києві: о 03:00 стрілки переводяться на 04:00 (23-годинна доба)
        val daySec = LocalDate.of(2026, 3, 29).atStartOfDay(kyiv).toEpochSecond()
        // Слот "15" = 14:00–15:00 за київським часом
        val slot = Schedule.slotInterval(daySec, 15, "no")
        assertNotNull(slot)
        val start = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(slot!![0]), kyiv)
        val end = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(slot[1]), kyiv)
        assertEquals(14, start.hour)
        assertEquals(0, start.minute)
        assertEquals(15, end.hour)
        assertEquals(0, end.minute)
        // Неіснуюча година 03:00–04:00 (слот "4") дає порожній інтервал
        assertNull(Schedule.slotInterval(daySec, 4, "no"))
    }

    @Test fun `осінній перехід на зимовий час не зсуває вечірні слоти`() {
        // 2026-10-25 у Києві: о 04:00 стрілки переводяться на 03:00 (25-годинна доба)
        val daySec = LocalDate.of(2026, 10, 25).atStartOfDay(kyiv).toEpochSecond()
        val slot = Schedule.slotInterval(daySec, 15, "first")
        assertNotNull(slot)
        val start = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(slot!![0]), kyiv)
        val end = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(slot[1]), kyiv)
        assertEquals(14, start.hour)
        assertEquals(0, start.minute)
        assertEquals(14, end.hour)
        assertEquals(30, end.minute)
    }

    @Test fun `суміжні інтервали графіка зливаються у вікна`() {
        val merged = Schedule.merge(
            listOf(longArrayOf(200, 300), longArrayOf(100, 200), longArrayOf(400, 500))
        )
        assertEquals(2, merged.size)
        assertArrayEquals(longArrayOf(100, 300), merged[0])
        assertArrayEquals(longArrayOf(400, 500), merged[1])
    }
}
