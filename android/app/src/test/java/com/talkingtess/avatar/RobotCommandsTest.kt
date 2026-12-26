package com.talkingtess.avatar

import com.talkingtess.avatar.robot.RobotCommands
import org.junit.Assert.*
import org.junit.Test

class RobotCommandsTest {
    @Test fun wakePhraseAndFollowUpGating() {
        assertNull(RobotCommands.addressed("Alexa turn on the lights", false))
        assertEquals("what do you see", RobotCommands.addressed("Hey Tess, what do you see", false))
        assertEquals("", RobotCommands.addressed("Tess!", false))
        assertEquals("how are you", RobotCommands.addressed("how are you", true))
        assertNull(RobotCommands.addressed("testing", false))
    }

    @Test fun cameraAndStopAreExplicit() {
        assertTrue(RobotCommands.isLook("What's this?"))
        assertTrue(RobotCommands.isLook("Look at this!"))
        assertFalse(RobotCommands.isLook("I like the look of this"))
        assertTrue(RobotCommands.isStop("Go to sleep."))
        assertFalse(RobotCommands.isStop("Tell me how to stop a print"))
    }
}
