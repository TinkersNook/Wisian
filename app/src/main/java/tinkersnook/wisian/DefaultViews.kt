package tinkersnook.wisian

/** Cities a country-sized map can open on, in the order they are preferred when a map covers several. */
object DefaultViews {
    private val cities = listOf(
        // The middle of England (Meriden): quiet country, so a first view of a country-sized map draws little.
        Triple("Middle of England", 52.4440, -1.6340),
        Triple("London", 51.5074, -0.1278),
        Triple("Edinburgh", 55.9533, -3.1883),
        Triple("Cardiff", 51.4816, -3.1791),
        Triple("Belfast", 54.5973, -5.9301),
        Triple("Dublin", 53.3498, -6.2603),
        Triple("Paris", 48.8566, 2.3522),
        Triple("Berlin", 52.5200, 13.4050),
        Triple("Madrid", 40.4168, -3.7038),
        Triple("Rome", 41.9028, 12.4964),
    )

    /** The first city inside the area, or null when none is. */
    fun within(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): Pair<Double, Double>? =
        cities.firstOrNull { it.second in minLat..maxLat && it.third in minLon..maxLon }?.let { Pair(it.second, it.third) }
}
