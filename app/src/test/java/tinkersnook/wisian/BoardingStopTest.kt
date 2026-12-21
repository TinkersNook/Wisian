package tinkersnook.wisian

import org.junit.Assert.assertEquals
import org.junit.Test
import tinkersnook.wisian.engine.TrainTimetable
import java.io.File

/** A train that calls at two stations the person can reach is boarded at the one with the shorter walk. */
class BoardingStopTest {
    @Test fun boardsWhereTheWalkIsShortest() {
        val f = File.createTempFile("ttest", ".tt")
        f.writeText("H\t20261201000000\t2026-12-14\t1\nS\tAAA\tA\t50.00\t0.0\nS\tBBB\tB\t50.01\t0.0\nS\tCCC\tC\t50.50\t0.0\nT\t0\tXX\t0,,600;1,605,606;2,660,\n")
        val tt = TrainTimetable.read(f)!!
        f.delete()
        val result = tt.plan(intArrayOf(0, 1), intArrayOf(30, 5), intArrayOf(2), intArrayOf(0), 540)
        assertEquals(1, result.size)
        assertEquals(1, result[0].legs.first().from)
        assertEquals(5, result[0].walkInMin)
    }
}
