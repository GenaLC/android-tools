package com.callagent.gateway.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The own-number fields in Settings.
 *
 * Each field belongs to exactly one key: a SIM's slot has its own, and a
 * phone that cannot read a SIM has the single legacy key.  A field that
 * shows the legacy value is a fallback — it is not this SIM's number — and
 * saving the screen must not turn it into one.
 *
 * The bug these tests pin down: saving used to write whatever the field
 * displayed into the per-SIM key, so the shared value became this SIM's
 * number, and the shared value then followed whichever SIM happened to be
 * visible.  The number in the field changed without anyone touching it.
 */
class OwnNumberSettingsTest {

    // ── What the fields show ──────────────────────────────

    @Test
    fun `every SIM shows its own number`() {
        val fields = OwnNumberSettings.fields(
            simSlots = listOf(0, 1),
            stored = mapOf(0 to "44231", 1 to "44232"),
            legacy = "44231"
        )
        assertEquals(listOf(0, 1), fields.map { it.slot })
        assertEquals("44231", fields[0].shown)
        assertEquals("44232", fields[1].shown)
        assertFalse(fields[0].fallback)
        assertFalse(fields[1].fallback)
    }

    @Test
    fun `a SIM without a number of its own shows nothing`() {
        // Only the lowest slot may fall back to the shared number; for the
        // other slots the shared number belongs to a different SIM.
        val fields = OwnNumberSettings.fields(
            simSlots = listOf(0, 1),
            stored = mapOf(0 to "44231", 1 to ""),
            legacy = "44231"
        )
        assertEquals("", fields[1].shown)
        assertFalse(fields[1].fallback)
    }

    @Test
    fun `the lowest SIM without a number of its own shows the shared one, marked as shared`() {
        val fields = OwnNumberSettings.fields(
            simSlots = listOf(0, 1),
            stored = mapOf(0 to "", 1 to "44232"),
            legacy = "44231"
        )
        assertEquals("44231", fields[0].shown)
        assertTrue(fields[0].fallback)
        assertEquals("44232", fields[1].shown)
        assertFalse(fields[1].fallback)
    }

    @Test
    fun `a phone that cannot read a SIM shows the shared number`() {
        val fields = OwnNumberSettings.fields(
            simSlots = emptyList(),
            stored = emptyMap(),
            legacy = "44231"
        )
        assertEquals(1, fields.size)
        assertEquals(-1, fields[0].slot)
        assertEquals("44231", fields[0].shown)
        assertFalse(fields[0].fallback)
    }

    // ── What saving writes ────────────────────────────────

    @Test
    fun `an untouched field writes nothing`() {
        val fields = OwnNumberSettings.fields(
            simSlots = listOf(0),
            stored = mapOf(0 to "44231"),
            legacy = "44231"
        )
        assertTrue(OwnNumberSettings.save(fields, mapOf(0 to "44231")).isEmpty())
    }

    @Test
    fun `the shared number shown as a fallback is not written as this SIM's number`() {
        // The core of the bug: the field only displayed the shared value, so
        // saving it must not turn it into a number of this SIM's own.
        val fields = OwnNumberSettings.fields(
            simSlots = listOf(0),
            stored = mapOf(0 to ""),
            legacy = "44231"
        )
        val writes = OwnNumberSettings.save(fields, mapOf(0 to "44231"))
        assertFalse(writes.containsKey("own_number_slot_0"))
    }

    @Test
    fun `a number typed into a field is written`() {
        val fields = OwnNumberSettings.fields(
            simSlots = listOf(0),
            stored = mapOf(0 to ""),
            legacy = ""
        )
        val writes = OwnNumberSettings.save(fields, mapOf(0 to "44232"))
        assertEquals("44232", writes["own_number_slot_0"])
    }

    @Test
    fun `a cleared field is written as empty`() {
        val fields = OwnNumberSettings.fields(
            simSlots = listOf(0),
            stored = mapOf(0 to "44231"),
            legacy = "44231"
        )
        val writes = OwnNumberSettings.save(fields, mapOf(0 to ""))
        assertEquals("", writes["own_number_slot_0"])
    }

    @Test
    fun `the shared number does not follow a SIM that was not touched`() {
        // Editing one SIM must not drag the shared value along: that is how
        // the number of one line ended up on another.
        val fields = OwnNumberSettings.fields(
            simSlots = listOf(0, 1),
            stored = mapOf(0 to "44231", 1 to "44232"),
            legacy = "44231"
        )
        val writes = OwnNumberSettings.save(fields, mapOf(0 to "44231", 1 to "44299"))
        assertEquals("44299", writes["own_number_slot_1"])
        assertFalse(writes.containsKey("own_number"))
    }

    @Test
    fun `the shared number follows the lowest SIM when that one is changed`() {
        // The shared value is the fallback for everything that does not know
        // which SIM it is dealing with, so it follows the lowest SIM — but
        // only when that number was changed on purpose.
        val fields = OwnNumberSettings.fields(
            simSlots = listOf(0, 1),
            stored = mapOf(0 to "44231", 1 to "44232"),
            legacy = "44231"
        )
        val writes = OwnNumberSettings.save(fields, mapOf(0 to "44233", 1 to "44232"))
        assertEquals("44233", writes["own_number_slot_0"])
        assertEquals("44233", writes["own_number"])
    }

    @Test
    fun `a phone without a readable SIM writes the shared number`() {
        val fields = OwnNumberSettings.fields(
            simSlots = emptyList(),
            stored = emptyMap(),
            legacy = "44231"
        )
        val writes = OwnNumberSettings.save(fields, mapOf(-1 to "44299"))
        assertEquals("44299", writes["own_number"])
    }

    @Test
    fun `an untouched shared number is left alone`() {
        val fields = OwnNumberSettings.fields(
            simSlots = emptyList(),
            stored = emptyMap(),
            legacy = "44231"
        )
        assertTrue(OwnNumberSettings.save(fields, mapOf(-1 to "44231")).isEmpty())
    }
}
