package dev.flashproject.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantSwitchTest {
    @Test fun temporarySecureSettingIsNotPersistentRole() {
        assertEquals(AssistantSwitch.Selection.TEMPORARY, AssistantSwitch.selection(true, false))
    }

    @Test fun registeredAndActiveIsReadyBeforeAndAfterRestart() {
        assertEquals(AssistantSwitch.Selection.FLASH, AssistantSwitch.selection(true, true))
    }

    @Test fun roleHeldButServiceNotYetActiveIsNotReady() {
        assertEquals(AssistantSwitch.Selection.PENDING, AssistantSwitch.selection(false, true))
    }

    @Test fun selectingAnotherAssistantStopsFlashKeyHandling() {
        assertEquals(AssistantSwitch.Selection.OTHER, AssistantSwitch.selection(false, false))
        assertEquals(AssistantSwitch.Selection.TEMPORARY, AssistantSwitch.selection(true, false))
    }

    @Test fun legacyDevicesUseActualActiveService() {
        assertEquals(AssistantSwitch.Selection.FLASH, AssistantSwitch.selection(true, null))
        assertEquals(AssistantSwitch.Selection.OTHER, AssistantSwitch.selection(false, null))
    }
}
