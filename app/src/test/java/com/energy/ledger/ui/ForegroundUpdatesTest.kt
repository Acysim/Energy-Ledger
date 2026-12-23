package com.energy.ledger.ui

import com.energy.ledger.data.UpdateManifest
import com.energy.ledger.data.updateSources
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ForegroundUpdatesTest {
    private val release = UpdateManifest(13, "2.9.1", apkUrls = listOf("https://example.org/release.apk"))
    private val gate = ForegroundUpdates()

    @Test fun laterOnlyClosesThisVisitAndEachReturnChecksAgain() {
        var state: UpdateStep = UpdateStep.Idle()
        var checks = 0
        repeat(4) {
            gate.start(state) {
                checks++
                state = release.promptState(12, ignored = 0, manual = false)
            }
            assertEquals(UpdateStep.Available(release), state)
            state = UpdateStep.Idle() // "稍后", back and tapping outside only dismiss the dialog.
            gate.start(state) { fail("same foreground session") }
            gate.stop(changingConfigurations = true)
            gate.start(state) { fail("rotation") }
            gate.stop(changingConfigurations = false)
        }
        assertEquals(4, checks)
    }

    @Test fun ignoreSurvivesProcessRestartButNextVersionManualAndForcedChecksStillPrompt() {
        val ignored = release.versionCode
        repeat(2) {
            var result: UpdateStep? = null
            ForegroundUpdates().start(UpdateStep.Idle()) {
                result = release.promptState(12, ignored, manual = false)
            }
            assertTrue(result is UpdateStep.Idle)
        }
        assertTrue(release.promptState(12, ignored, manual = true) is UpdateStep.Available)
        assertTrue(release.copy(versionCode = 14).promptState(12, ignored, false) is UpdateStep.Available)
        assertTrue(release.copy(forceUpdate = true).promptState(12, ignored, false) is UpdateStep.Available)
        assertTrue(release.promptState(13, 0, true) is UpdateStep.Idle)
        assertTrue(release.promptState(14, 0, false) is UpdateStep.Idle)
    }

    @Test fun returningDuringTransferOrAnotherPromptKeepsOneFlow() {
        for (state in listOf(UpdateStep.Checking, UpdateStep.Available(release), UpdateStep.BackingUp,
                UpdateStep.Downloading(1, 150, 500), UpdateStep.Ready(release, File("ready.apk")),
                UpdateStep.Cancelling, UpdateStep.Failed("网络错误"))) {
            gate.start(state) { fail("Interrupted $state") }
            gate.stop(false)
        }
        var checks = 0
        gate.start(UpdateStep.Idle()) { checks++ }
        assertEquals(1, checks)
    }

    @Test fun expiredPendingApkChecksOnceWhenForeground() {
        var checks = 0
        gate.expiredInstall { fail("not open yet") }
        gate.start(UpdateStep.Checking) { fail("pending APK") }
        gate.expiredInstall { checks++ }
        gate.stop(false)
        gate.expiredInstall { fail("background") }
        assertEquals(1, checks)
    }

    @Test fun defaultSourcesAlwaysCheckedAndCustomAddressesRequireLocalTrust() {
        val defaults = updateSources("")
        val url = "https://example.org/private/manifest.json"
        assertEquals(defaults, updateSources(automaticSourceText("", false)))
        assertEquals(defaults, updateSources(automaticSourceText(url, false)))
        assertEquals(listOf(url), updateSources(automaticSourceText(url, true)))
    }
}
