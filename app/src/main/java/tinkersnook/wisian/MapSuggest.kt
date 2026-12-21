package tinkersnook.wisian

/** A Mapsforge country map and the rough box it covers (south, west, north, east). */
class SuggestedMap(val name: String, val file: String, val sizeMb: Int, val s: Double, val w: Double, val n: Double, val e: Double) {
    val url: String get() = MapCatalogue.downloadUrl(MapCatalogue.ROOT + "europe/" + file)
    fun contains(lat: Double, lon: Double) = lat in s..n && lon in w..e
    val area: Double get() = (n - s) * (e - w)
}

/** Picks the country map for a position. Outside the countries listed, or on a border, the person chooses. */
object MapSuggest {
    private val maps = listOf(
        SuggestedMap("Isle of Man", "isle-of-man.map", 5, 54.0, -4.9, 54.5, -4.3),
        SuggestedMap("Guernsey and Jersey", "guernsey-jersey.map", 4, 49.1, -2.7, 49.75, -2.0),
        SuggestedMap("Andorra", "andorra.map", 3, 42.4, 1.4, 42.7, 1.8),
        SuggestedMap("Liechtenstein", "liechtenstein.map", 3, 47.04, 9.47, 47.28, 9.64),
        SuggestedMap("Monaco", "monaco.map", 1, 43.72, 7.40, 43.76, 7.44),
        SuggestedMap("Luxembourg", "luxembourg.map", 32, 49.4, 5.7, 50.2, 6.55),
        SuggestedMap("Malta", "malta.map", 7, 35.8, 14.1, 36.1, 14.6),
        SuggestedMap("Great Britain", "great-britain.map", 1536, 49.8, -8.7, 60.95, 1.8),
        SuggestedMap("Ireland and Northern Ireland", "ireland-and-northern-ireland.map", 323, 51.3, -10.7, 55.45, -5.85),
        SuggestedMap("France", "france.map", 3380, 41.3, -5.2, 51.2, 9.7),
        SuggestedMap("Germany", "germany.map", 3072, 47.2, 5.8, 55.1, 15.1),
        SuggestedMap("Netherlands", "netherlands.map", 903, 50.7, 3.3, 53.6, 7.25),
        SuggestedMap("Belgium", "belgium.map", 494, 49.5, 2.5, 51.55, 6.45),
        SuggestedMap("Spain", "spain.map", 1126, 35.9, -9.4, 43.85, 3.35),
        SuggestedMap("Portugal", "portugal.map", 365, 36.9, -9.55, 42.2, -6.15),
        SuggestedMap("Italy", "italy.map", 1638, 36.6, 6.6, 47.1, 18.55),
        SuggestedMap("Switzerland", "switzerland.map", 319, 45.8, 5.95, 47.85, 10.5),
        SuggestedMap("Austria", "austria.map", 528, 46.35, 9.5, 49.05, 17.2),
        SuggestedMap("Denmark", "denmark.map", 321, 54.55, 8.0, 57.8, 15.2),
        SuggestedMap("Norway", "norway.map", 1741, 57.9, 4.5, 71.2, 31.2),
        SuggestedMap("Sweden", "sweden.map", 792, 55.3, 10.9, 69.1, 24.2),
        SuggestedMap("Finland", "finland.map", 677, 59.8, 20.5, 70.1, 31.6),
        SuggestedMap("Poland", "poland.map", 1536, 49.0, 14.1, 54.85, 24.2),
        SuggestedMap("Czech Republic", "czech-republic.map", 578, 48.55, 12.1, 51.1, 18.9),
        SuggestedMap("Iceland", "iceland.map", 92, 63.3, -24.6, 66.6, -13.4),
    )

    /** The smallest listed map whose box holds the position, or null. */
    fun forPosition(lat: Double, lon: Double): SuggestedMap? = maps.filter { it.contains(lat, lon) }.minByOrNull { it.area }
}
