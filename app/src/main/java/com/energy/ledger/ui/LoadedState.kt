package com.energy.ledger.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/** Reset immediately when the source changes, including before a masked image is redrawn. */
@Composable
internal fun <T> loadedState(initial: T, vararg keys: Any?, read: suspend () -> T): State<T> {
    val state = remember(*keys) { mutableStateOf(initial) }
    LaunchedEffect(state) { state.value = read() }
    return state
}
