package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class BraveRecordTest {
    @Test fun validatesRangeAndOptionalConfidence() {
        assertNotNull(BraveRecord.parse(1, "3200", "", "", "unknown"))
        assertNotNull(BraveRecord.parse(1, "3200", "2900", "3500", "passed"))
        assertNull(BraveRecord.parse(1, "28277", "", "", "passed"))
        assertNull(BraveRecord.parse(1, "-1", "", "", "unknown"))
        assertNull(BraveRecord.parse(1, "3200", "3300", "3500", "passed"))
        assertNull(BraveRecord.parse(1, "3200", "", "3500", "passed"))
        assertNull(BraveRecord.parse(1, "3200", "bad", "3500", "passed"))
        assertNull(BraveRecord.parse(1, "3200", "", "", "invalid"))
    }
    @Test fun historyRoundTripsAndIgnoresInvalidRows() {
        val first = BraveRecord(1, 2000, 1800, 2200, "passed")
        val second = BraveRecord(2, 3000, null, null, "unknown")
        assertEquals(listOf(second, first), BraveRecord.decode(BraveRecord.encode(listOf(first, second)) + "\ninvalid"))
    }
    @Test fun flaggedResultsDoNotAdvanceMilestones() {
        val valid = BraveRecord(1, 3200, null, null, "passed")
        val flagged = BraveRecord(2, 6000, null, null, "flagged")
        assertEquals(valid, BraveRecord.latestUsable(listOf(flagged, valid)))
        assertNull(BraveRecord.latestUsable(listOf(flagged)))
        assertEquals(4000, BraveRecord.nextMilestone(3200))
        assertEquals(2000, BraveRecord.nextMilestone(1000))
        assertNull(BraveRecord.nextMilestone(28276))
    }
}
