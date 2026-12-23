package com.energy.ledger.ui

import com.energy.ledger.data.PanDownload
import com.energy.ledger.data.UpdateManifest
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class UpdateFlowTest {
    private val pan = PanDownload("网盘下载", "https://pan.example.org/share", "0024")
    private val release = UpdateManifest(10, "2.8", apkUrls = listOf("https://example.org/update.apk"),
        panDownload = pan)
    private val archive = "Download/EnergyLedger/backups/test.json"

    @Test fun directUpdateBacksUpBeforeTransferAndReturnsVerifiedFile() = runBlocking {
        val steps = mutableListOf<String>()
        val apk = File("verified.apk")
        val state = prepareUpdate(UpdateRequest(release, UpdateChannel.DIRECT), {
            steps += "backup"
            archive
        }) {
            assertEquals(release, it)
            steps += "download"
            apk
        }
        assertEquals(listOf("backup", "download"), steps)
        assertEquals(UpdateStep.Ready(release, apk), state)
    }

    @Test fun externalDownloadBacksUpOnceAndDoesNotFetchAnApk() = runBlocking {
        var count = 0
        val state = prepareUpdate(UpdateRequest(release, UpdateChannel.PAN), {
            count++
            archive
        }) { error("no direct download") }
        assertEquals(1, count)
        assertEquals(UpdateStep.OpenPan(pan), state)
    }

    @Test fun neitherChannelContinuesWhenTheBackupFails() = runBlocking {
        for (channel in UpdateChannel.entries) {
            val request = UpdateRequest(release, channel)
            val failure = prepareUpdate(request, { throw IOException("存储空间不足") }) {
                error("download was started before the backup")
            } as UpdateStep.Failed
            assertEquals(request, failure.request)
            assertTrue(failure.message.contains("存储空间不足"))
            assertTrue(prepareUpdate(request, { "" }) { error("missing path") } is UpdateStep.Failed)
        }
    }

    @Test fun cancellationNeverOpensAnExternalLink() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                prepareUpdate(UpdateRequest(release, UpdateChannel.PAN), { throw CancellationException() }) {
                    error("unexpected transfer")
                }
            }
        }
    }
}
