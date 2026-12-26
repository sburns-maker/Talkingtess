package com.talkingtess.avatar

import com.talkingtess.avatar.robot.RobotCommands
import com.talkingtess.avatar.robot.RobotInitiative
import org.junit.Assert.*
import org.junit.Test

class RobotInitiativeTest {
    @Test fun rivalryIsGatedAndDoesNotSpeakWakeWord() {
        val policy = RobotInitiative()
        policy.reset(0)
        assertFalse(RobotCommands.isRivalAddress("I talked to Alexa"))
        assertTrue(RobotCommands.isRivalAddress("Alexa, what time is it?"))
        assertNull(policy.rivalry("I talked to Alexa", 1, 12))
        val remark = policy.rivalry("Hey Alexa, hello", 2, 12)
        assertNotNull(remark)
        assertFalse(remark!!.contains("Alexa", ignoreCase = true))
        assertNull(policy.rivalry("Alexa", 120001, 12))
        assertNotNull(policy.rivalry("Alexa", 120002, 12))
    }

    @Test fun silenceAndQuietHours() {
        val policy = RobotInitiative()
        policy.reset(0)
        assertNull(policy.idle(179999, 13))
        assertNull(policy.idle(180000, 22))
        assertNull(policy.idle(180000, 6))
        assertNotNull(policy.idle(180000, 7))
        assertNull(policy.idle(181000, 7))
        policy.activity(350000)
        assertNull(policy.idle(500000, 7))
    }

    @Test fun snapshotsAreThrottledAndPresenceIsEdgeTriggered() {
        val policy = RobotInitiative()
        policy.reset(0)
        assertFalse(policy.shouldScan(89999, 12))
        assertFalse(policy.shouldScan(90000, 23))
        assertTrue(policy.shouldScan(90000, 12))
        assertFalse(policy.shouldScan(90001, 12))
        assertNull(policy.presence(listOf("Furniture"), 90001, 12))
        assertNotNull(policy.presence(listOf("Person"), 90002, 12))
        assertNull(policy.presence(listOf("Person"), 300000, 12))
        assertNull(policy.presence(emptyList(), 300001, 12))
        assertNotNull(policy.presence(listOf("Person"), 300002, 12))
    }
}
