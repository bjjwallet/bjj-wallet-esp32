package pub.airlock.domain

import com.ionspin.kotlin.bignum.integer.BigInteger

/** Exact ledger decimals, including XRPL exponent notation. Never uses a binary float. */
object LedgerAmount {
    fun decimal(raw: String): String {
        requireInput(raw.length in 1..256, InputError.PUBLIC_DATA_INVALID)
        val match =
            Regex("([+-]?)([0-9]+)(?:\\.([0-9]+))?(?:[eE]([+-]?[0-9]{1,3}))?").matchEntire(raw)
                ?: throw InputException(InputError.PUBLIC_DATA_INVALID)
        val fraction = match.groupValues[3]
        val exponent = match.groupValues[4].ifEmpty { "0" }.toInt()
        requireInput(exponent in -100..100, InputError.PUBLIC_DATA_INVALID)
        val digits = match.groupValues[2] + fraction
        val point = match.groupValues[2].length + exponent
        val value =
            when {
                point <= 0 -> "0." + "0".repeat(-point) + digits
                point >= digits.length -> digits + "0".repeat(point - digits.length)
                else -> digits.take(point) + "." + digits.drop(point)
            }
        val whole = value.substringBefore('.').trimStart('0').ifEmpty { "0" }
        val rest = value.substringAfter('.', "").trimEnd('0')
        requireInput(rest.length <= 100 && whole.length <= 100, InputError.PUBLIC_DATA_INVALID)
        val canonical = whole + if (rest.isEmpty()) "" else ".$rest"
        return if (canonical != "0" && match.groupValues[1] == "-") "-$canonical" else canonical
    }

    fun fromAtomic(value: String, decimals: Int): String {
        requireInput(value.matches(Regex("-?[0-9]{1,100}")), InputError.PUBLIC_DATA_INVALID)
        val formatted = Amount.display(value.removePrefix("-"), decimals)
        return if (value.startsWith('-') && formatted != "0") "-$formatted" else formatted
    }

    fun sum(values: List<String>): String {
        if (values.isEmpty()) return "0"
        val clean = values.map(::decimal)
        val scale = clean.maxOf { it.substringAfter('.', "").length }
        val total =
            clean.fold(BigInteger.ZERO) { total, value ->
                val digits = Amount.atomic(value.removePrefix("-"), scale)
                total + BigInteger.parseString(if (value.startsWith('-')) "-$digits" else digits)
            }
        val negative = total < BigInteger.ZERO
        val magnitude = if (negative) -total else total
        return (if (negative) "-" else "") + Amount.display(magnitude.toString(), scale)
    }

    fun difference(before: String, after: String): Pair<String, Boolean>? {
        val a = decimal(before)
        val b = decimal(after)
        val scale = maxOf(a.substringAfter('.', "").length, b.substringAfter('.', "").length)
        fun integer(value: String): BigInteger {
            val magnitude = Amount.atomic(value.removePrefix("-"), scale)
            return BigInteger.parseString(if (value.startsWith('-')) "-$magnitude" else magnitude)
        }
        val delta = integer(b) - integer(a)
        if (delta == BigInteger.ZERO) return null
        val incoming = delta > BigInteger.ZERO
        val positive = if (incoming) delta else -delta
        return Amount.display(positive.toString(), scale) to incoming
    }
}
