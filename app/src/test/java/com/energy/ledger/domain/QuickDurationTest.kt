package com.energy.ledger.domain

import org.junit.Assert.*
import org.junit.Test

class QuickDurationTest {
    @Test fun stepsClampAtBothEnds() {
        assertEquals(listOf(45, 55, 65, 75), listOf(-15, -5, 5, 15).map { QuickDuration.adjust(60, it) })
        assertEquals(1, QuickDuration.adjust(9, -15))
        assertEquals(1440, QuickDuration.adjust(1438, 5))
    }

    @Test fun exactMinutesMustBeIntegersInRange() {
        for (minutes in 1..1440) assertEquals(minutes, QuickDuration.parse(minutes.toString()))
        for (invalid in listOf("", " ", "-1", "+1", "0", "1.5", "1441", "10000000000")) {
            assertNull(QuickDuration.parse(invalid))
        }
    }
}
