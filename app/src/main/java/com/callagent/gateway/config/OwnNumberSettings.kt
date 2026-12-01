package com.callagent.gateway.config

/**
 * The own-number fields in Settings.
 *
 * Every field owns exactly one key: a SIM's slot has its own
 * (`own_number_slot_<slot>`), and a phone that cannot read a SIM has the
 * single legacy key (`own_number`).  A field that shows the legacy value is
 * a fallback — it is not this SIM's number — and saving the screen must not
 * turn it into one.
 *
 * Why this is not done in the Activity: the old behaviour wrote whatever the
 * field displayed into the per-SIM key, so the shared value silently became
 * this SIM's number, and the shared value followed whichever SIM happened to
 * be visible.  The number in the field then changed on its own — after a
 * restart the field was rebuilt from the stored value, and the stored value
 * was the one the fallback had committed.
 */
object OwnNumberSettings {

    /** The device-level number, used when no SIM can be told apart. */
    const val LEGACY_KEY = "own_number"

    fun key(slot: Int): String =
        if (slot < 0) LEGACY_KEY else "own_number_slot_$slot"

    /**
     * One field on screen.
     *
     * @param slot     the SIM slot the field belongs to, -1 when no SIM can
     *                 be read
     * @param shown    what the field displays
     * @param fallback true when [shown] is the shared number shown to a SIM
     *                 that has none of its own
     */
    data class Field(val slot: Int, val shown: String, val fallback: Boolean)

    /**
     * The fields to show for the SIMs that are visible right now.
     *
     * @param simSlots the slots of the visible SIMs, in slot order
     * @param stored   the number each slot has of its own
     * @param legacy   the shared number
     */
    fun fields(simSlots: List<Int>, stored: Map<Int, String>, legacy: String): List<Field> {
        if (simSlots.isEmpty()) return listOf(Field(-1, legacy, fallback = false))
        val lowest = simSlots.min()
        return simSlots.map { slot ->
            val own = stored[slot].orEmpty()
            when {
                own.isNotEmpty() -> Field(slot, own, fallback = false)
                // The shared number belongs to whichever SIM was in use, so
                // it is offered to the lowest one and marked as shared.
                slot == lowest && legacy.isNotEmpty() -> Field(slot, legacy, fallback = true)
                else -> Field(slot, "", fallback = false)
            }
        }
    }

    /**
     * The keys to write when the screen is saved.
     *
     * Only a field that was actually changed is written.  A field left alone
     * keeps what it had: the shared number shown as a fallback never becomes
     * this SIM's number, and the shared number never follows a SIM that was
     * not touched.  A field that was changed on purpose is written, and the
     * shared number follows the lowest SIM when that one is the one that
     * changed.
     *
     * @param fields  the fields as they were shown
     * @param current the field contents now, by slot
     * @return the keys to write, and the values to write them with
     */
    fun save(fields: List<Field>, current: Map<Int, String>): Map<String, String> {
        val writes = LinkedHashMap<String, String>()
        val lowest = fields.filter { it.slot >= 0 }.minByOrNull { it.slot }
        for (field in fields) {
            val now = current[field.slot].orEmpty()
            if (now == field.shown) continue
            writes[key(field.slot)] = now
            // The shared number is the fallback for everything that does not
            // know which SIM it is dealing with, so it follows the lowest
            // SIM — but only when that number was changed on purpose.
            if (lowest != null && field.slot == lowest.slot) writes[LEGACY_KEY] = now
        }
        return writes
    }
}
