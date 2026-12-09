package com.skywatch360.gcs.missions

import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.mavlink.MavCmd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaypointFileTest {
    // As written by Mission Planner "Save WP File" (tabs, home first, relative-alt frame 3).
    private val missionPlanner = """
        QGC WPL 110
        0	1	0	16	0	0	0	0	47.397742	8.545594	488.000000	1
        1	0	3	22	0.000000	0.000000	0.000000	0.000000	0.00000000	0.00000000	20.000000	1
        2	0	3	16	0.000000	0.000000	0.000000	0.000000	47.39880000	8.54560000	30.000000	1
        3	0	3	16	5.000000	0.000000	0.000000	0.000000	47.39870000	8.54720000	35.000000	1
        4	0	3	20	0.000000	0.000000	0.000000	0.000000	0.00000000	0.00000000	0.000000	1
    """.trimIndent()

    @Test fun parsesMissionPlannerFile() {
        val items = WaypointFile.parse(missionPlanner)
        assertEquals(5, items.size)
        assertEquals(MavCmd.NAV_TAKEOFF, items[1].command)
        assertEquals(20.0, items[1].alt, 1e-9)
        assertEquals(47.3987, items[3].lat, 1e-9)
        assertEquals(5f, items[3].param1)
        assertEquals(3, items[3].frame)
        assertEquals(MavCmd.NAV_RETURN_TO_LAUNCH, items[4].command)
    }

    @Test fun importedMissionValidatesClean() {
        val items = WaypointFile.parse(missionPlanner)
        val issues = MissionValidator.validate(items, LatLon(47.397742, 8.545594), 500.0, 120.0)
        assertFalse(issues.any { it.severity == IssueSeverity.ERROR })
    }

    @Test fun spaceSeparatedAndBlankLinesAccepted() {
        val items = WaypointFile.parse("QGC WPL 110\n\n0 1 0 16 0 0 0 0 47.1 8.1 400 1\r\n1 0 3 16 0 0 0 0 47.2 8.2 30 1\n")
        assertEquals(2, items.size)
        assertEquals(8.2, items[1].lon, 1e-9)
    }

    @Test fun writeThenParseRoundTrips() {
        val items = WaypointFile.parse(missionPlanner)
        assertEquals(items, WaypointFile.parse(WaypointFile.write(items)))
    }

    @Test fun rejectsBadFiles() {
        fun fails(text: String, fragment: String) {
            val e = runCatching { WaypointFile.parse(text) }.exceptionOrNull()
            assertTrue("expected failure for: $text", e is WaypointFile.FormatException)
            assertTrue(e!!.message, e.message!!.contains(fragment))
        }
        fails("", "empty")
        fails("<?xml version=\"1.0\"?>", "Not a waypoint file")
        fails("QGC WPL 100\n0 1 0 16 0 0 0 0 1 1 1 1", "Unsupported version")
        fails("QGC WPL 110\n0 1 0 16 0 0 0", "expected 12 fields")
        fails("QGC WPL 110\n0 1 0 16 0 0 0 0 abc 8 400 1", "bad latitude")
        fails("QGC WPL 110\n", "no mission items")
    }
}
