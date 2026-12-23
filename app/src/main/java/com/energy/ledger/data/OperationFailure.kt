package com.energy.ledger.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow

internal class OperationFailure(val stage: String, cause: Exception) : Exception(cause)

internal inline fun <T> atStage(stage: String, work: () -> T): T = try {
    work()
} catch (e: CancellationException) {
    throw e
} catch (e: OperationFailure) {
    throw e
} catch (e: Exception) {
    throw OperationFailure(stage, e)
}

internal fun Throwable.operationDetails(defaultStage: String): String {
    val label = (this as? OperationFailure)?.stage ?: defaultStage
    val error = if (this is OperationFailure) cause ?: this else this
    val summary = generateSequence(error) { it.cause }.take(3).joinToString(" → ") {
        val reason = it.message.orEmpty().substringBefore(" (code 1 SQLITE_ERROR): , while compiling:")
            .replace(Regex("""(?i)(?:Bearer\s+|sk-)[^\s,]+"""), "〔已隐藏〕")
            .replace(Regex("""(?i)(token|api[_-]?key|password)\s*[:=]\s*\S+"""), "〔已隐藏〕")
            .replace(Regex("""\s+"""), " ").take(180)
        it.javaClass.simpleName + if (reason.isBlank()) "" else " · $reason"
    }
    return "[$label] $summary"
}

// Process-only diagnostics. Worker failures are visible when the user returns to Settings.
internal object CollectionDiagnostics {
    val last = MutableStateFlow<String?>(null)
    fun record(error: Throwable, defaultStage: String = "自动采集") {
        last.value = error.operationDetails(defaultStage)
    }
}
