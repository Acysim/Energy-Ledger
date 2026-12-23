package com.energy.ledger.ui

import com.energy.ledger.data.UpdateManifest

/** Retained by the activity ViewModel, including across configuration changes. */
internal class ForegroundUpdates {
    private var foreground = false

    fun start(step: UpdateStep, check: () -> Unit) {
        if (foreground) return
        foreground = true
        // A visible prompt or a transfer already owns the update UI.
        if (step is UpdateStep.Idle) check()
    }

    fun stop(changingConfigurations: Boolean) {
        if (!changingConfigurations) foreground = false
    }

    fun expiredInstall(check: () -> Unit) {
        if (foreground) check()
    }
}

// An imported address needs local approval. An empty string selects the built-in sources.
internal fun automaticSourceText(saved: String, trusted: Boolean) = if (trusted) saved else ""

internal fun UpdateManifest.promptState(installed: Int, ignored: Int, manual: Boolean): UpdateStep =
    when {
        shouldOffer(installed, ignored, manual) -> UpdateStep.Available(this)
        isNewerThan(installed) -> UpdateStep.Idle("已忽略 v$versionName")
        else -> UpdateStep.Idle("当前已是最新版本")
    }
