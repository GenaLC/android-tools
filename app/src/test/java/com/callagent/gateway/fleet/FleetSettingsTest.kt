package com.callagent.gateway.fleet

import android.content.SharedPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FleetSettingsTest {

    @Test
    fun `a panel is usable when it has an address and a pairing code`() {
        assertTrue(FleetSettings.isReady("https://fleet.example.com", "123456"))
    }

    @Test
    fun `without an address there is nothing to talk to`() {
        assertFalse(FleetSettings.isReady("", "123456"))
        assertFalse(FleetSettings.isReady("not a url", "123456"))
    }

    @Test
    fun `a wrong pairing code is not usable`() {
        assertFalse(FleetSettings.isReady("https://fleet.example.com", "12345"))
    }

    @Test
    fun `a pairing that went to the disk is kept`() {
        val prefs = FakePrefs()
        assertTrue(FleetSettings.savePairing(prefs, URL, DEVICE, SECRET, NAME, enabled = true))
        val settings = FleetSettings.load(prefs)
        assertTrue(settings.paired)
        assertTrue(settings.agentWanted)
        assertTrue(settings.deviceSecret == SECRET)
    }

    @Test
    fun `a pairing that could not be written down is taken back`() {
        val prefs = FakePrefs()
        // The disk refuses the write.
        prefs.commitAnswer = false

        val written = FleetSettings.savePairing(
            prefs, URL, DEVICE, SECRET, NAME, enabled = true
        )

        assertFalse("the pairing was not written to the disk", written)
        // commit() puts the values into the memory before it writes them to
        // the disk, so the phone would look paired — and would run an agent
        // with a secret that is not on the disk.  The secret goes out again:
        // the phone looks "not paired" and the agent has nothing to run with.
        val settings = FleetSettings.load(prefs)
        assertFalse("the phone still looks paired", settings.paired)
        assertFalse("the agent would still be raised", settings.agentWanted)
        assertTrue("the secret is still in the memory", settings.deviceSecret.isEmpty())
    }

    private companion object {
        const val URL = "https://fleet.example.com"
        const val DEVICE = "gw-1"
        const val SECRET = "a1b2c3d4e5f60718293a4b5c6d7e8f90"
        const val NAME = "Bandit-1001"
    }

    /**
     * The preferences of the phone, faked.
     *
     * The framework writes the values into the memory first and to the disk
     * after that, and answers false when the disk refused them — and the
     * memory keeps the values all the same.  The fake does the same, so a
     * refused write leaves the phone looking paired: that is the whole point
     * of the test above.
     *
     * The notification of the listeners is the framework's business and is
     * not modelled here: what the test is about is the state of the values.
     */
    private class FakePrefs : SharedPreferences {

        val values = mutableMapOf<String, Any?>()

        /** What commit() answers: false is a disk that refused the write. */
        var commitAnswer = true

        override fun getAll(): MutableMap<String, *> = values

        override fun getString(key: String, defValue: String?): String? =
            values[key] as? String ?: defValue

        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            values[key] as? MutableSet<String> ?: defValues

        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            values[key] as? Boolean ?: defValue

        override fun contains(key: String): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = FakeEditor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener
        ) {
            // Nothing listens here.
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener
        ) {
            // Nothing listens here.
        }

        /** The changes, gathered and then written into the map at once. */
        private inner class FakeEditor : SharedPreferences.Editor {

            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()

            override fun putString(key: String, value: String?): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun putStringSet(
                key: String,
                values: MutableSet<String>?
            ): SharedPreferences.Editor {
                pending[key] = values
                return this
            }

            override fun putInt(key: String, value: Int): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun remove(key: String): SharedPreferences.Editor {
                removed += key
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                removed += values.keys
                return this
            }

            override fun commit(): Boolean {
                // The values go into the memory first; the disk is written
                // after that, and it is the disk that may refuse.
                write()
                return commitAnswer
            }

            override fun apply() {
                write()
            }

            private fun write() {
                removed.forEach { values.remove(it) }
                values.putAll(pending)
            }
        }
    }
}
