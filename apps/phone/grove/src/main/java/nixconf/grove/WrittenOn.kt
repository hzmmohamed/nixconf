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
}
