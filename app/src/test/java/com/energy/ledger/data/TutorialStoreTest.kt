package com.energy.ledger.data

import org.junit.Assert.*
import org.junit.Test

class TutorialStoreTest {
    @Test fun onlyFirstInstallWithNoHistoryIsEligible() {
        for (flags in 0..31) {
            val result = needsFirstGuide(flags and 1 != 0, flags and 2 != 0, flags and 4 != 0,
                flags and 8 != 0, 1000, if (flags and 16 == 0) 1000 else 2000)
            assertEquals("flags=$flags", flags == 0, result)
        }
    }

    @Test fun unknownInstallationTimesNeverPrompt() {
        assertFalse(needsFirstGuide(false, false, false, false, 0, 0))
        assertFalse(needsFirstGuide(false, false, false, false, 99, 3))
    }
}
