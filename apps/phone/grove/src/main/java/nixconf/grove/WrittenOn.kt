package nixconf.grove

import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import kotlinx.serialization.Serializable

/** How exactly the user knows when a paper entry was written. */
enum class Precision { day, month, season, year }

/** Northern meteorological seasons: spring Mar-May, summer Jun-Aug, autumn Sep-Nov, winter Dec-Feb. */
enum class Season { spring, summer, autumn, winter }

/**
 * When a paper entry was written, as an inclusive span of ISO dates ([from]..[to]) plus how
 * precisely it is known. [guess] marks a date the user estimated.
 */
@Serializable
data class WrittenOn(
    val from: String,
    val to: String,
    val precision: Precision,
    val guess: Boolean = false,
)

val WrittenOn.fromDate: LocalDate get() = LocalDate.parse(from)
val WrittenOn.toDate: LocalDate get() = LocalDate.parse(to)

object WrittenOns {
    fun day(d: LocalDate, guess: Boolean = false) = WrittenOn(d.toString(), d.toString(), Precision.day, guess)

    fun month(y: Int, m: Int, guess: Boolean = false): WrittenOn {
        val ym = YearMonth.of(y, m)
        return WrittenOn(ym.atDay(1).toString(), ym.atEndOfMonth().toString(), Precision.month, guess)
    }

    /** For [Season.winter], [year] is the year its December falls in. */
    fun season(year: Int, s: Season, guess: Boolean = false): WrittenOn {
        val first = when (s) {
            Season.spring -> LocalDate.of(year, Month.MARCH, 1)
            Season.summer -> LocalDate.of(year, Month.JUNE, 1)
            Season.autumn -> LocalDate.of(year, Month.SEPTEMBER, 1)
            Season.winter -> LocalDate.of(year, Month.DECEMBER, 1)
        }
        val last = YearMonth.from(first.plusMonths(2)).atEndOfMonth()
        return WrittenOn(first.toString(), last.toString(), Precision.season, guess)
    }

    fun year(y: Int, guess: Boolean = false) =
        WrittenOn(LocalDate.of(y, 1, 1).toString(), LocalDate.of(y, 12, 31).toString(), Precision.year, guess)

    /** Day [d] of [m]/[y], clamped to the month's length (a wheel left on the 31st, then February). */
    fun dayIn(y: Int, m: Int, d: Int, guess: Boolean = false): WrittenOn {
        val ym = YearMonth.of(y, m)
        return day(ym.atDay(d.coerceIn(1, ym.lengthOfMonth())), guess)
    }

    /**
     * The season [d] falls in, with its year as [season] takes it: January and February
     * belong to the winter whose December came the year before.
     */
    fun seasonOf(d: LocalDate): Pair<Int, Season> = when (d.monthValue) {
        in 3..5 -> d.year to Season.spring
        in 6..8 -> d.year to Season.summer
        in 9..11 -> d.year to Season.autumn
        12 -> d.year to Season.winter
        else -> d.year - 1 to Season.winter
    }
}

/**
 * The same time at another [precision] (the written-on picker's chips), keeping [WrittenOn.guess].
 * Coarser: the unit around [WrittenOn.from] (14 Jan 2020 → Winter 2019/20). Finer: the first
 * unit that starts inside the span (2019 → Spring 2019, Jan 2019, 1 Jan 2019).
 */
fun WrittenOn.withPrecision(precision: Precision): WrittenOn {
    val from = fromDate
    return when (precision) {
        Precision.day -> WrittenOns.day(from, guess)
        Precision.month -> WrittenOns.month(from.year, from.monthValue, guess)
        Precision.year -> WrittenOns.year(from.year, guess)
        Precision.season -> {
            val (y, s) = WrittenOns.seasonOf(from)
            val around = WrittenOns.season(y, s, guess)
            // Only a year starts before its first season does (January is last winter's).
            if (this.precision == Precision.year && around.fromDate < from) {
                val (ny, ns) = WrittenOns.seasonOf(around.toDate.plusDays(1))
                WrittenOns.season(ny, ns, guess)
            } else {
                around
            }
        }
    }
}
