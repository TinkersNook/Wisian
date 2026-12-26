package tinkersnook.wisian.engine

import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.abs

/** One line of a journey's directions and the metres along the route from which it is the current one. */
class JourneyStep(val text: String, val at: Double)

/** The wording of train and bus journeys: walking turns, when to leave, and when timetables may have changed. */
object JourneySteps {
    private const val PAST_TURN_M = 15.0   // a step becomes current a little way past the turn before it
    private const val SETTLE_M = 40.0      // the first turn stays on show while the position settles
    private val POINTS = arrayOf("north", "north east", "east", "south east", "south", "south west", "west", "north west")

    private fun turnWords(turn: Double): String = when {
        abs(turn) >= 150 -> "turn around"
        abs(turn) >= 100 -> if (turn > 0) "turn sharp right" else "turn sharp left"
        abs(turn) >= 60 -> if (turn > 0) "turn right" else "turn left"
        else -> if (turn > 0) "bear right" else "bear left"
    }

    /** Every turn of a walk, each with its distance from the one before; [offsetM] is where the walk starts on the whole route. */
    fun walk(plan: RoutePlan, offsetM: Double, distance: (Double) -> String): List<JourneyStep> {
        // A straight line (no path on the map to follow) has no turns to give.
        if (plan.size < 2 || (plan.size == 2 && plan.names.all { it == null })) return emptyList()
        val head = "Head " + POINTS[((Router.headingAhead(plan, 0.0) + 22.5) / 45.0).toInt() % 8]
        val out = ArrayList<JourneyStep>()
        var done = 0.0
        while (out.size < 200) {
            val cue = Router.nextCue(plan, done) ?: break
            val turn = turnWords(cue.turnDeg) + (cue.name?.let { " onto $it" } ?: "") + " in " + distance(cue.distM)
            val text = if (out.isEmpty()) "$head, then $turn" else turn.replaceFirstChar { it.uppercase() }
            out.add(JourneyStep(text, offsetM + if (out.isEmpty()) 0.0 else maxOf(SETTLE_M, done + PAST_TURN_M)))
            done += cue.distM
        }
        if (out.isEmpty()) out.add(JourneyStep("$head.", offsetM))
        return out
    }

    /** Minutes of day to leave: the walk and five minutes for a ticket before [dep], rounded down to five minutes. */
    fun leaveBy(dep: Int, walkMin: Int): Int = Math.floorDiv(dep - walkMin - 5, 5) * 5

    fun clock(minutes: Int): String = "%02d:%02d".format(Math.floorMod(minutes, 1440) / 60, Math.floorMod(minutes, 60))

    private fun sunday(year: Int, month: Int, which: Int): LocalDate {
        var d = LocalDate.of(year, month, 1)
        while (d.dayOfWeek != DayOfWeek.SUNDAY) d = d.plusDays(1)
        return d.plusWeeks(which - 1L)
    }

    /** True when a national rail timetable change (mid May, mid December) falls after [from] and no later than [to]. */
    fun railChangeBetween(from: LocalDate, to: LocalDate): Boolean =
        (from.year..to.year).flatMap { listOf(sunday(it, 5, 3), sunday(it, 12, 2)) }.any { it.isAfter(from) && !it.isAfter(to) }

    /** True over Christmas and New Year and at Easter, when services often differ from the timetable held. */
    fun holidayPeriod(day: LocalDate): Boolean {
        if ((day.monthValue == 12 && day.dayOfMonth >= 24) || (day.monthValue == 1 && day.dayOfMonth <= 2)) return true
        val y = day.year
        val a = y % 19; val b = y / 100; val c = y % 100
        val h = (19 * a + b - b / 4 - (8 * b + 13) / 25 + 15) % 30
        val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
        val m = (a + 11 * h + 19 * l) / 433
        val easter = LocalDate.of(y, (h + l - 7 * m + 90) / 25, (h + l - 7 * m + 33 * ((h + l - 7 * m + 90) / 25) + 19) % 32)
        return !day.isBefore(easter.minusDays(2)) && !day.isAfter(easter.plusDays(1))
    }
}
