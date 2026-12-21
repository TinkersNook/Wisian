package tinkersnook.wisian

import org.junit.Assert.assertEquals
import org.junit.Test

/** Search results put a place before roads that only have its name in theirs, then the closest match, then the nearer. */
class PlaceRankTest {
    private fun hit(name: String, road: Boolean, distM: Double) = PlaceHit(PlaceEntry(name, road, 51.0, -1.0, ""), distM)
    private fun names(hits: List<PlaceHit>) = hits.map { it.entry.name }

    @Test fun placeComesBeforeNearerRoadWithItsName() {
        val ranked = PlaceIndex.rank(listOf(hit("Salisbury Road", true, 200.0), hit("Salisbury", false, 30_000.0)), "Salisbury")
        assertEquals(listOf("Salisbury", "Salisbury Road"), names(ranked))
    }

    @Test fun roadIsFoundByTypingMoreOfItsName() {
        val ranked = PlaceIndex.rank(listOf(hit("Salisbury Road West", true, 100.0), hit("Salisbury Road", true, 900.0)), "Salisbury Road")
        assertEquals(listOf("Salisbury Road", "Salisbury Road West"), names(ranked))
    }

    @Test fun wholeNameBeforeNameThatStartsWithItBeforeOthers() {
        val ranked = PlaceIndex.rank(listOf(hit("Great Salisbury", false, 10.0), hit("Salisbury Plain", false, 20.0), hit("Salisbury", false, 30.0)), "Salisbury")
        assertEquals(listOf("Salisbury", "Salisbury Plain", "Great Salisbury"), names(ranked))
    }

    @Test fun nearerFirstWhenOtherwiseEqual() {
        val ranked = PlaceIndex.rank(listOf(hit("Salisbury", false, 5_000.0), hit("Salisbury", false, 50.0)), "Salisbury")
        assertEquals(listOf(50.0, 5_000.0), ranked.map { it.distM })
    }

    @Test fun placeBeforeRoadEvenWhenTheRoadIsAnExactMatch() {
        val ranked = PlaceIndex.rank(listOf(hit("Bexhill", true, 10.0), hit("Bexhill-on-Sea", false, 20.0)), "Bexhill")
        assertEquals(listOf("Bexhill-on-Sea", "Bexhill"), names(ranked))
    }
}
