package com.energy.ledger.data

import java.io.File
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudUpdatesTest {
    @get:Rule val temp = TemporaryFolder()
    private val mirrors = listOf("https://cdn.example/app.apk", "https://github.com/user/project/app.apk")
    private val abcSha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val release = UpdateManifest(7, "2.5", apkUrls = mirrors, sha256 = abcSha)

    // Intercept HTTPS calls in-process. No DNS, keys, installed packages or public servers.
    private fun client(responder: (Request) -> Response) = CloudUpdates(OkHttpClient.Builder()
        .addInterceptor { chain -> responder(chain.request()) }.build())

    private fun Request.reply(payload: String, code: Int = 200, range: String? = null) = Response.Builder()
        .request(this).protocol(Protocol.HTTP_1_1).code(code).message("test")
        .apply { if (range != null) header("Content-Range", range) }
        .body(payload.toResponseBody()).build()

    private fun partial() = File(temp.root, "pending-updates/7-$abcSha.apk").apply {
        parentFile!!.mkdirs()
        writeText("a")
    }

    @Test fun onlyHigherVersionCodesAreOffered() {
        assertTrue(release.copy(versionName = "1").isNewerThan(6))
        assertFalse(release.copy(versionName = "99.99").isNewerThan(7))
        assertFalse(release.isNewerThan(8))
    }

    @Test fun sourceListTrimsDuplicatesAndRejectsPasswordOrHttp() {
        val address = "https://example.org/update-manifest.json"
        assertEquals(listOf(address), updateSources(" $address \n\n$address "))
        listOf("http://example.org", "https://user:pass@example.org", "broken").forEach {
            assertThrows(IllegalArgumentException::class.java) { updateSources(it) }
        }
        assertThrows(IllegalArgumentException::class.java) { release.copy(sha256 = "xyz").validated() }
        assertThrows(IllegalArgumentException::class.java) {
            release.copy(apkUrls = listOf("http://example.org/app.apk")).validated()
        }
    }

    @Test fun invalidAndStaleManifestsFallThroughToNewRelease() {
        val hosts = mutableListOf<String>()
        val service = client { request ->
            val host = request.url.host
            hosts += host
            when (host) {
                "a.example" -> throw IOException("offline")
                "b.example" -> request.reply("<html>Not JSON</html>")
                else -> {
                    val code = if (host == "c.example") 6 else 7
                    request.reply("""{"versionCode":$code,"versionName":"2.5","forceUpdate":true,
                        "apkUrls":["https://cdn.example/apk"],"changelog":["新版本"],"future":1}""")
                }
            }
        }
        val manifest = service.check(('a'..'e').map { "https://$it.example/update.json" }, 6)
        assertEquals(listOf("a.example", "b.example", "c.example", "d.example"), hosts)
        assertEquals(7, manifest.versionCode)
        assertTrue(manifest.forceUpdate)
        assertEquals("新版本", manifest.changelog.single())
    }

    @Test fun knownSha256AndUppercaseHashValidateWithNextMirrorAfterBadBytes() {
        assertEquals(abcSha, "abc".byteInputStream().use { it.updateSha256() })
        var checked = 0
        var lastProgress = 0L
        val service = client { request ->
            request.reply(if (request.url.host == "cdn.example") "bad" else "abc")
        }
        val result = service.download(release.copy(sha256 = abcSha.uppercase()), temp.root, {
            assertEquals("abc", it.readText())
            checked++
        }) { source, bytes, _ -> if (source == 2) lastProgress = bytes }
        assertEquals(1, checked)
        assertEquals("abc", result.readText())
        assertEquals(3L, lastProgress)
    }

    @Test fun badChecksumNeverReachesPackageInspectionOrProvider() {
        val service = client { it.reply("corrupted") }
        val error = assertThrows(UpdateFailure::class.java) {
            service.download(release, temp.root, { fail("must not pass checksum") }) { _, _, _ -> }
        }
        assertTrue(error.message!!.contains("SHA-256"))
        assertTrue(File(temp.root, "verified-updates").listFiles().isNullOrEmpty())
    }

    @Test fun resumeAfterSourceFailureKeepsVerifiedPrefixAndReportsFinalSize() {
        partial()
        val service = client { request ->
            assertEquals("bytes=1-", request.header("Range"))
            if (request.url.host == "cdn.example") throw IOException("network")
            request.reply("bc", 206, "bytes 1-2/3")
        }
        val result = service.download(release, temp.root, {}) { _, _, total ->
            if (total != null) assertEquals(3L, total.toLong())
        }
        assertEquals("abc", result.readText())
    }

    @Test fun serverIgnoringRangeReplacesPartialInsteadOfAppending() {
        partial()
        val result = client { request ->
            assertEquals("bytes=1-", request.header("Range"))
            request.reply("abc")
        }.download(release, temp.root, {}) { _, _, _ -> }
        assertEquals("abc", result.readText())
    }

    @Test fun invalidContentRangeStartsOneFreshDownload() {
        partial()
        val requests = mutableListOf<String?>()
        val result = client { request ->
            val range = request.header("Range")
            requests += range
            if (range == null) request.reply("abc") else request.reply("bc", 206, "bytes 0-1/3")
        }.download(release, temp.root, {}) { _, _, _ -> }
        assertEquals(listOf("bytes=1-", null), requests)
        assertEquals("abc", result.readText())
    }

    @Test fun packageRejectionEvenWithoutHashPreventsInstallation() {
        val service = client { it.reply("abc") }
        assertThrows(UpdateFailure::class.java) {
            service.download(release.copy(sha256 = null), temp.root, {
                throw UpdateFailure("签名不一致")
            }) { _, _, _ -> }
        }
        assertTrue(File(temp.root, "verified-updates").listFiles().isNullOrEmpty())
    }
}
