package com.energy.ledger.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface TaskState<out T> {
    data object Idle : TaskState<Nothing>
    data class Running(val progressText: String) : TaskState<Nothing>
    data class Success<T>(val value: T) : TaskState<T>
    data class Error(val details: String) : TaskState<Nothing>
}

/** The producer belongs to the application. Collectors can come and go independently. */
class ProcessTask<T>(private val scope: CoroutineScope) {
    private val current = MutableStateFlow<TaskState<T>>(TaskState.Idle)
    val state: StateFlow<TaskState<T>> = current.asStateFlow()

    @Synchronized
    fun start(progress: String, onlyIfIdle: Boolean = false, work: suspend () -> T): Boolean {
        if (current.value is TaskState.Running || (onlyIfIdle && current.value != TaskState.Idle)) return false
        current.value = TaskState.Running(progress)
        scope.launch {
            current.value = try {
                TaskState.Success(work())
            } catch (e: CancellationException) {
                current.value = TaskState.Idle
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is ApiException -> e.displayMessage
                    is IllegalArgumentException -> e.message ?: "输入无效"
                    else -> "操作未完成（${e.javaClass.simpleName}），请重试"
                }
                TaskState.Error(message)
            }
        }
        return true
    }

    @Synchronized
    fun reset() {
        if (current.value !is TaskState.Running) current.value = TaskState.Idle
    }
}
