package com.reivex.browser.nearby

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class NearbyDeviceIdentityTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nearby-device-identity", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun removesControlsAndBidirectionalOverridesAndNormalizesSpaces() {
        val clean = NearbyDeviceIdentityPolicy.sanitizeName("  Ana\u0000\u202e   Lima\t\u2066 Jr\u2069  ")
        assertEquals("Ana Lima Jr", clean)
        assertEquals(47, NearbyDeviceIdentityPolicy.sanitizeName("a ".repeat(60)).length)
        assertEquals(48, NearbyDeviceIdentityPolicy.sanitizeName("🙂".repeat(60)).codePointCount(0,
            NearbyDeviceIdentityPolicy.sanitizeName("🙂".repeat(60)).length))
    }

    @Test fun legacyPreferencesUseNeutralNameAndSafeDefaultIcon() {
        val identity = NearbyDeviceIdentityStore(context).read()
        assertEquals("", identity.name)
        assertEquals("Este aparelho", identity.displayName)
        assertEquals(NearbyDeviceIdentityPolicy.DEFAULT_ICON_ID, identity.iconId)
        assertEquals("ReiVex Android", NearbyDeviceIdentityPolicy.pairingLabel(identity, shareCustomName = true))
    }

    @Test fun nameAndIconPersistAndUnknownIconsFallBackToAvailableResource() {
        val written = NearbyDeviceIdentityStore(context).write("  Cozinha  ", "tablet")
        val reloaded = NearbyDeviceIdentityStore(context).read()
        assertEquals("Cozinha", written.name)
        assertEquals(written, reloaded)
        assertTrue(NearbyDeviceIdentityPolicy.availableIcons.any { it.id == reloaded.iconId })

        context.getSharedPreferences("nearby-device-identity", Context.MODE_PRIVATE).edit()
            .putString("local_icon", "file://personal-photo").commit()
        assertEquals(NearbyDeviceIdentityPolicy.DEFAULT_ICON_ID, NearbyDeviceIdentityStore(context).read().iconId)
    }

    @Test fun customNameIsSentOnlyAfterPerPairOptInAndOnlyThroughExistingLabelField() {
        val identity = NearbyDeviceIdentityPolicy.normalize("Tablet Sala", "devices")
        assertEquals(NearbyDeviceIdentityPolicy.GENERIC_PAIR_LABEL,
            NearbyDeviceIdentityPolicy.pairingLabel(identity, shareCustomName = false))
        assertEquals("Tablet Sala", NearbyDeviceIdentityPolicy.pairingLabel(identity, shareCustomName = true))
        assertEquals(NearbyDeviceIdentityPolicy.GENERIC_PAIR_LABEL,
            NearbyDeviceIdentityPolicy.pairingLabel(identity.copy(name = ""), shareCustomName = true))
        assertFalse(NearbySecurityPolicy.sanitizeDeviceName("Phone\u202eName").contains('\u202e'))
    }
}
