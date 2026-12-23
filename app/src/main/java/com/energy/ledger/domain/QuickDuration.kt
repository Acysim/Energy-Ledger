package com.energy.ledger.domain

object QuickDuration {
    val range = 1..1440
    fun adjust(current: Int, step: Int) = (current + step).coerceIn(range)
    fun parse(input: String): Int? =
        input.takeIf { it.all(Char::isDigit) }?.toIntOrNull()?.takeIf { it in range }
}
