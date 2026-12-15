package app.bookaspace.fbs.data

import java.text.Collator
import java.util.Locale

/**
 * How .NET sorts strings that are sorted in memory (`OrderBy(x => x.Name)`): by the culture's rules, so `alpha` comes before `Beta`, and not by code
 * point. (The same names sorted by the database are in the order of its collation, `utf8mb4_bin`: that is code points.)
 */
object CultureOrder {
    val comparator: Comparator<String> = Collator.getInstance(Locale.ROOT).let { collator -> Comparator { a, b -> collator.compare(a, b) } }
}
