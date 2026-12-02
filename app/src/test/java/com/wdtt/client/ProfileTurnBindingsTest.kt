package com.wdtt.client

import org.junit.Assert.*
import org.junit.Test

class ProfileTurnBindingsTest {
    private fun grant(provider: String): TurnBindingConfig = TurnBindingConfig.parse(
        """{"provider":"$provider","peer":"vpn.example:56000","url":"https://vpn.example/api/turn-binding","grant":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}""",
    )

    @Test
    fun switchingToOwnAccountPreservesBothImportedGrantsAndProvider() {
        val imported = ProfileTurnBindings("max", listOf(grant("vk"), grant("max")), defaultTunnel = true)
        val profile = requireNotNull(LegacyMrttLink.importProfile(LegacyMrttLink.shareProfile("VPN", "password", imported)))
        val options = ProfileTurnBindings.parse(requireNotNull(profile.importedBinding))
        assertTrue(options.serverSelected)
        val own = ProfileTurnBindings.parse(options.copy(serverSelected = false).encode())
        assertFalse(own.serverSelected)
        assertEquals("max", own.selected)
        assertEquals(listOf("vk", "max"), own.grants.map { it.provider })
        assertTrue(own.defaultTunnel)
        val server = ProfileTurnBindings.parse(own.copy(serverSelected = true).encode())
        assertTrue(server.serverSelected)
        assertEquals(options.active.grant, server.active.grant)
    }

    @Test
    fun oldBindingDefaultsToServerAccount() {
        assertTrue(ProfileTurnBindings.parse(grant("vk").encode()).serverSelected)
    }

    @Test
    fun serverGrantCapsWorkersInsteadOfForcingItsMaximum() {
        assertEquals(7, grant("max").workerCount(7))
        assertEquals(20, grant("max").workerCount(100))
        assertEquals(1, grant("vk").workerCount(0))
    }
}
