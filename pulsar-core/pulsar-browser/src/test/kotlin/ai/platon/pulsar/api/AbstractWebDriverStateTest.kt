package ai.platon.pulsar.api

import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.common.config.ImmutableConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class AbstractWebDriverStateTest {

    private lateinit var driver: TestWaitDriver

    @BeforeEach
    fun setUp() {
        val browserSettings = BrowserSettings(ImmutableConfig())
        val browser: AbstractBrowser = mock()
        whenever(browser.settings).thenReturn(browserSettings)
        driver = TestWaitDriver(browser)
    }

    @Test
    @DisplayName("normal lifecycle INIT -> WORKING -> READY -> WORKING -> RETIRED -> QUIT")
    fun testNormalLifecycleTransitions() {
        assertTrue(driver.isInit)
        assertTrue(driver.startWork())
        assertTrue(driver.isWorking)
        assertTrue(driver.free())
        assertTrue(driver.isReady)
        assertTrue(driver.startWork())
        assertTrue(driver.isWorking)

        driver.retire()
        assertTrue(driver.isRetired)

        driver.close()
        assertTrue(driver.isQuit)
    }

    @Test
    @DisplayName("free and startWork refuse RETIRED drivers")
    fun testFreeAndStartWorkRefuseRetired() {
        driver.startWork()
        driver.retire()
        assertTrue(driver.isRetired)

        assertFalse(driver.free())
        assertTrue(driver.isRetired)
        assertFalse(driver.startWork())
        assertTrue(driver.isRetired)
    }

    @Test
    @DisplayName("free, startWork and retire do not resurrect QUIT drivers")
    fun testQuitIsTerminal() {
        driver.startWork()
        driver.close()
        assertTrue(driver.isQuit)

        assertFalse(driver.free())
        assertTrue(driver.isQuit)
        assertFalse(driver.startWork())
        assertTrue(driver.isQuit)

        // retire() must not downgrade QUIT to RETIRED
        driver.retire()
        assertTrue(driver.isQuit)
        assertFalse(driver.isRetired)
    }

    @Test
    @DisplayName("startWork refuses WORKING drivers")
    fun testStartWorkRefusesAlreadyWorking() {
        assertTrue(driver.startWork())
        assertFalse(driver.startWork())
        assertTrue(driver.isWorking)
    }

    @Test
    @DisplayName("markCrashed is sticky and blocks recycling")
    fun testMarkCrashedIsSticky() {
        assertFalse(driver.isCrashed)
        assertTrue(driver.markCrashed("transport closed"))
        assertTrue(driver.isCrashed)
        assertEquals("transport closed", driver.crashReason)
        assertTrue(driver.status.contains("CRASHED"))
        assertFalse(driver.markCrashed("second"))
        assertEquals("transport closed", driver.crashReason)

        assertFalse(driver.free())
        assertFalse(driver.startWork())
        assertTrue(driver.isCrashed)

        val state = driver.quickCheckHealthy("check")
        assertTrue(state.isNotOK)
        assertTrue(state.message.contains("crashed"), "unexpected message: ${state.message}")
    }

    @Test
    @DisplayName("quickCheckHealthy rejects retired drivers")
    fun testQuickCheckHealthyRejectsRetired() {
        driver.retire()
        val state = driver.quickCheckHealthy()
        assertTrue(state.isNotOK)
        assertTrue(state.message.contains("retired"), "unexpected message: ${state.message}")
    }

    @Test
    @DisplayName("crash reason is exposed when provided")
    fun testCrashReasonExposed() {
        driver.markCrashed("socket timeout")
        assertNotNull(driver.crashReason)
        assertEquals("socket timeout", driver.crashReason)
    }
}
