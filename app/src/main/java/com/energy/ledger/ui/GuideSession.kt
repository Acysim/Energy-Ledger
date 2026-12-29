package com.energy.ledger.ui

import com.energy.ledger.data.GuideLaunch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class GuideTargetId(val tab: Int) {
    ENERGY(0), QUICK(0), RHYTHM(0), HEALTH(3), RULES(3), REPLAY(3)
}

internal sealed interface GuidePhase {
    data object Waiting : GuidePhase
    data class Showing(val target: GuideTargetId, val replayMode: Boolean) : GuidePhase
    data object Permissions : GuidePhase
    data object Ready : GuidePhase
}

/** One session per LedgerViewModel. Only the first run can enter the permission flow on exit. */
internal class GuideSession(
    private val scope: CoroutineScope,
    private val claim: suspend () -> GuideLaunch,
    private val persist: suspend () -> Unit,
    private val onError: (String) -> Unit
) {
    private val current = MutableStateFlow<GuidePhase>(GuidePhase.Waiting)
    val phase = current.asStateFlow()
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            current.value = try {
                when (claim()) {
                    GuideLaunch.FIRST -> GuidePhase.Showing(GuideTargetId.ENERGY, replayMode = false)
                    GuideLaunch.SILENT -> GuidePhase.Permissions
                    GuideLaunch.ANOTHER_WINDOW -> GuidePhase.Ready
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onError("无法确认首次安装，可在「我的」中打开使用教程。")
                GuidePhase.Permissions
            }
        }
    }

    fun permissionsHandled() {
        current.compareAndSet(GuidePhase.Permissions, GuidePhase.Ready)
    }

    fun replay(from: GuideTargetId = GuideTargetId.ENERGY) {
        current.compareAndSet(GuidePhase.Ready, GuidePhase.Showing(from, replayMode = true))
    }

    fun next() {
        val step = current.value as? GuidePhase.Showing ?: return
        val next = GuideTargetId.entries.getOrNull(step.target.ordinal + 1)
        if (next == null) skip() else current.value = step.copy(target = next)
    }

    fun previous() {
        val step = current.value as? GuidePhase.Showing ?: return
        val previous = GuideTargetId.entries.getOrNull(step.target.ordinal - 1) ?: return
        current.value = step.copy(target = previous)
    }

    fun back() {
        if ((current.value as? GuidePhase.Showing)?.target == GuideTargetId.ENERGY) skip() else previous()
    }

    fun skip() {
        val step = current.value as? GuidePhase.Showing ?: return
        if (step.replayMode) {
            current.value = GuidePhase.Ready
            return
        }
        // Close immediately. Don't open another window until the DataStore transaction has finished.
        current.value = GuidePhase.Waiting
        scope.launch {
            try {
                persist()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onError("未能保存教程进度，下次打开时可能再次显示。")
            }
            current.value = GuidePhase.Permissions
        }
    }
}
