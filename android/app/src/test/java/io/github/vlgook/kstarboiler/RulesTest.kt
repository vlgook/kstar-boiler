package io.github.vlgook.kstarboiler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Правила з таблиці в README.md при типових порогах. */
class RulesTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private val hour = 60 * min

    private val cfg = Rules.Cfg(
        socOn = 80, socOff = 40, socOffUnsched = 50, leadMin = 5, floorSoc = 25,
        capKwh = 10.0, reserveSoc = 20, tolMin = 15
    )

    /** Мережа є, SoC між порогами, пауз і ручного режиму немає. */
    private val grid = Rules.In(
        now = now, dataOk = true, island = false, soc = 60.0, pauseUntil = 0, nextOn = 0,
        lastWanted = null, plugOn = null, ovOn = null, ovUntil = 0,
        unsched = false, schedEnd = 0, loadW = Double.NaN
    )
    private val emergency = grid.copy(island = true, unsched = true)
    /** Відключення за графіком: ще 3 год, дім споживає 1 кВт, тобто 30% від 10 кВт·год. */
    private val scheduled = grid.copy(island = true, nextOn = now + 3 * hour, schedEnd = now + 3 * hour, loadW = 1000.0)

    private fun want(i: Rules.In) = Rules.decide(i, cfg).want

    // ---- пороги SoC ----

    @Test fun `з мережею вмикає від 80 і вимикає до 40`() {
        assertEquals(true, want(grid.copy(soc = 80.0, lastWanted = false)))
        assertEquals(false, want(grid.copy(soc = 40.0, lastWanted = true)))
    }

    @Test fun `без мережі теж вмикає від 80`() {
        assertEquals(true, want(emergency.copy(soc = 80.0, lastWanted = false)))
        assertEquals(true, want(scheduled.copy(soc = 80.0, lastWanted = false)))
    }

    @Test fun `між порогами лишає попереднє рішення`() {
        assertEquals(true, want(grid.copy(lastWanted = true, plugOn = false)))
        assertEquals(false, want(grid.copy(lastWanted = false, plugOn = true)))
    }

    @Test fun `між порогами без попереднього рішення лишає стан розетки`() {
        assertEquals(true, want(grid.copy(plugOn = true)))
        assertNull(want(grid))
    }

    @Test fun `в аварійному відключенні вимикає до 50`() {
        assertEquals(true, want(emergency.copy(soc = 51.0, lastWanted = true)))
        assertEquals(false, want(emergency.copy(soc = 50.0, lastWanted = true)))
    }

    @Test fun `за графіком лишає дому заряд до кінця вікна`() {
        assertEquals(50, Rules.offThreshold(scheduled, cfg).first) // резерв 20% + 30% для дому
        assertEquals(true, want(scheduled.copy(soc = 51.0, lastWanted = true)))
        assertEquals(false, want(scheduled.copy(soc = 50.0, lastWanted = true)))
    }

    @Test fun `розрахований поріг не вищий за 75`() {
        assertEquals(75, Rules.offThreshold(scheduled.copy(loadW = 5000.0), cfg).first)
    }

    @Test fun `розрахований поріг не падає при некоректному резерві вище socOn - 5`() {
        assertEquals(80, Rules.offThreshold(scheduled, cfg.copy(reserveSoc = 80)).first)
    }

    @Test fun `без даних про навантаження діє звичайний поріг`() {
        assertEquals(40, Rules.offThreshold(scheduled.copy(loadW = Double.NaN), cfg).first)
    }

    // ---- поява мережі ----

    @Test fun `пауза після появи мережі сильніша за повний заряд`() {
        assertEquals(false, want(grid.copy(soc = 100.0, pauseUntil = now + 1)))
        assertEquals(true, want(grid.copy(soc = 100.0, pauseUntil = now)))
    }

    @Test fun `мережа за графіком приходить на вимкнений бойлер`() {
        fun at(nextOn: Long) = want(scheduled.copy(soc = 95.0, nextOn = nextOn, schedEnd = nextOn))
        assertEquals(true, at(now + 5 * min + 1))
        assertEquals(false, at(now + 5 * min))
        assertEquals(false, at(now - 15 * min)) // мережа запізнюється, допуск 15 хв
        assertEquals(true, at(now - 15 * min - 1))
    }

    @Test fun `якщо мережа вже є, перед кінцем вікна нічого не перемикає`() {
        assertEquals(true, want(grid.copy(nextOn = now + 2 * min, lastWanted = true)))
    }

    // ---- немає даних ----

    @Test fun `без свіжих даних не чіпає розетку`() {
        assertNull(want(grid.copy(dataOk = false, soc = 100.0, plugOn = false)))
        assertNull(want(emergency.copy(dataOk = false, soc = 5.0, plugOn = true)))
        assertNull(want(grid.copy(soc = Double.NaN)))
    }

    // ---- ручний режим ----

    @Test fun `ручний режим сильніший за правила і не запам'ятовується`() {
        val off = Rules.decide(grid.copy(soc = 100.0, ovOn = false, ovUntil = now + hour), cfg)
        assertEquals(false, off.want)
        assertFalse(off.remember)
        assertEquals(true, want(grid.copy(soc = 10.0, pauseUntil = now + hour, ovOn = true, ovUntil = now + hour)))
    }

    @Test fun `ручне ввімкнення без мережі знімається при 25`() {
        val manual = emergency.copy(ovOn = true, ovUntil = now + hour)
        assertEquals(true, want(manual.copy(soc = 26.0)))
        val out = Rules.decide(manual.copy(soc = 25.0), cfg)
        assertEquals(false, out.want)
        assertTrue(out.cancelOverride)
    }

    @Test fun `після завершення ручного режиму діють правила`() {
        assertEquals(false, want(grid.copy(soc = 40.0, ovOn = true, ovUntil = now)))
    }
}
