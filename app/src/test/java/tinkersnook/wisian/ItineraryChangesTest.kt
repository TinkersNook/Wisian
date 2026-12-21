package tinkersnook.wisian

import org.junit.Assert.assertEquals
import org.junit.Test
import tinkersnook.wisian.engine.TrainTimetable.Itinerary
import tinkersnook.wisian.engine.TrainTimetable.Leg

/** Changes count the trains and each walk or ride between stations, also one at the end. */
class ItineraryChangesTest {
    private fun leg(kind: Char) = Leg(kind, 0, 1, 0, 10, intArrayOf(0, 1))

    @Test fun oneTrainHasNoChange() = assertEquals(0, Itinerary(listOf(leg('T')), 0, 0).changes)
    @Test fun twoTrainsHaveOne() = assertEquals(1, Itinerary(listOf(leg('T'), leg('T')), 0, 0).changes)
    @Test fun rideBetweenTrainsCountsOneMore() = assertEquals(2, Itinerary(listOf(leg('T'), leg('U'), leg('T')), 0, 0).changes)
    @Test fun walkAtTheEndCounts() = assertEquals(3, Itinerary(listOf(leg('T'), leg('U'), leg('T'), leg('W')), 0, 0).changes)
    @Test fun noTrainHasNoChange() = assertEquals(0, Itinerary(listOf(leg('W')), 0, 0).changes)
}
