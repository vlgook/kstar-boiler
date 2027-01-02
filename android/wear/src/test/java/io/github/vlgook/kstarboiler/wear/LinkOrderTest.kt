package io.github.vlgook.kstarboiler.wear

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Тести захисту від запізнілих оновлень Data Layer і дублікатів між MessageClient та DataClient. */
class LinkOrderTest {

    @Test fun `новіший знімок не вважається застарілим`() {
        assertFalse(Link.isStale(savedTs = 1_000_000L, incomingTs = 1_000_500L))
        assertFalse(Link.isStale(savedTs = 1_000_000L, incomingTs = 1_000_000L))
        assertFalse(Link.isStale(savedTs = 0L, incomingTs = 1_000_000L))
    }

    @Test fun `старіший знімок у межах хвилини відкидається`() {
        assertTrue(Link.isStale(savedTs = 1_000_500L, incomingTs = 1_000_000L))
        assertTrue(Link.isStale(savedTs = 1_059_999L, incomingTs = 1_000_000L))
    }

    @Test fun `різкий зсув годинника понад хвилину не блокує оновлення`() {
        assertFalse(Link.isStale(savedTs = 1_060_000L, incomingTs = 1_000_000L))
        assertFalse(Link.isStale(savedTs = 2_000_000L, incomingTs = 1_000_000L))
    }

    @Test fun `дублікат від DataClient після MessageClient розпізнається`() {
        val j = """{"at":1000,"t":1001,"plug":0}"""
        assertTrue(Link.isDuplicate(1001L, j, 1001L, j))
        assertFalse(Link.isDuplicate(1001L, j, 1002L, j))
        assertFalse(Link.isDuplicate(1001L, j, 1001L, """{"at":1000,"t":1001,"plug":1}"""))
    }
}
