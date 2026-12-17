package com.wolf.installer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallerDefaultsTest {

    @Test
    fun `porta default é 5555`() {
        assertEquals(5555, InstallerDefaults.DEFAULT_PORT)
    }

    @Test
    fun `package do receiver WolfFloat é o alvo do ritual`() {
        assertEquals("com.gustavo.floatinghub.test", InstallerDefaults.WOLF_PACKAGE)
    }

    @Test
    fun `hex das portas 8080 e 8081 no tcp6`() {
        assertEquals("1F90", InstallerDefaults.HEX_PORT_8080)
        assertEquals("1F91", InstallerDefaults.HEX_PORT_8081)
    }

    @Test
    fun `service de acessibilidade do WolfFloat`() {
        assertTrue(InstallerDefaults.ACCESSIBILITY_SERVICE.contains("HubAccessibilityService"))
    }
}