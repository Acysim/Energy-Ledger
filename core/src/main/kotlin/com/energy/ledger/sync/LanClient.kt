package com.energy.ledger.sync

import java.io.IOException
import java.net.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.*
import kotlinx.serialization.Serializable
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

const val LAN_PORT = 38473
const val LAN_LIMIT = 32 * 1024 * 1024
const val LAN_PAIR_PATH = "/ledger/v1/pair"
const val LAN_SYNC_PATH = "/ledger/v1/sync"
const val LAN_DISCOVERY = "ENERGY-LEDGER/1"
private val pinFormat = Regex("[0-9a-f]{64}")
private val tokenFormat = Regex("[A-Za-z0-9_-]{43}")

@Serializable
data class LanCredentials(val address: String, val fingerprint: String, val token: String) {
    init {
        parseEndpoint(address)
        require(pinFormat.matches(fingerprint) && tokenFormat.matches(token)) { "配对信息无效，请重新配对" }
    }
    override fun toString() = "LanCredentials(已隐藏)"
}

fun shortFingerprint(fingerprint: String): String =
    fingerprint.take(16).uppercase().chunked(4).joinToString(" ")

fun lanFingerprint(cert: X509Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }

/** Only RFC 1918 unicast hosts. Loopback is reserved for local testing and development. */
fun isLanAddress(ip: InetAddress, allowLoopback: Boolean = false): Boolean =
    ip is Inet4Address && (ip.isSiteLocalAddress || (allowLoopback && ip.hostAddress == "127.0.0.1"))

private fun parseEndpoint(text: String): InetSocketAddress {
    val msg = "请输入局域网 IPv4 地址和端口，例如 192.168.1.5:38473"
    require(text.length in 7..32) { msg }
    val parts = text.trim().split(':')
    require(parts.size in 1..2) { msg }
    fun decimal(value: String, range: IntRange): Int {
        val n = value.toIntOrNull()
        require(n != null && n in range && value == n.toString()) { msg }
        return n
    }
    val octets = parts.first().split('.')
    require(octets.size == 4) { msg }
    val ip = InetAddress.getByAddress(ByteArray(4) { decimal(octets[it], 0..255).toByte() })
    require(isLanAddress(ip, true)) { msg }
    return InetSocketAddress(ip, parts.getOrNull(1)?.let { decimal(it, 1..65535) } ?: LAN_PORT)
}

private fun InetSocketAddress.display() = "${address.hostAddress}:$port"

private class LedgerTrust(private val pin: String?) : X509TrustManager {
    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        throw CertificateException("不接受客户端证书")

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val cert = chain.singleOrNull() ?: throw CertificateException("电脑证书不符")
        cert.checkValidity()
        if (cert.subjectX500Principal != cert.issuerX500Principal) throw CertificateException("电脑证书不符")
        cert.verify(cert.publicKey)
        if (pin != null && lanFingerprint(cert) != pin) throw CertificateException("电脑指纹已变更")
    }

    val context: SSLContext get() = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(this@LedgerTrust), null)
    }
}

/** Blocking I/O. Only inspect() can connect without the full pin, and sends no application bytes. */
object LanClient {
    fun inspect(address: String): String = safely {
        val endpoint = parseEndpoint(address)
        Socket(Proxy.NO_PROXY).use { tcp ->
            tcp.connect(endpoint, 4000)
            tcp.soTimeout = 6000
            val factory = LedgerTrust(null).context.socketFactory
            (factory.createSocket(tcp, endpoint.address.hostAddress, endpoint.port, true) as SSLSocket).use { tls ->
                tls.enabledProtocols = tls.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
                tls.startHandshake()
                lanFingerprint(tls.session.peerCertificates.single() as X509Certificate)
            }
        }
    }

    /** The user must first compare shortFingerprint(inspect(address)) to the PC display. */
    fun pair(address: String, code: String, fingerprint: String): LanCredentials {
        require(code.matches(Regex("[0-9]{6}"))) { "请输入六位配对码" }
        val endpoint = parseEndpoint(address)
        val token = post(endpoint, fingerprint, code, null)
        return LanCredentials(endpoint.display(), fingerprint, token)
    }

    fun sync(credentials: LanCredentials, request: String): String =
        post(parseEndpoint(credentials.address), credentials.fingerprint, request, credentials.token)

    private fun post(endpoint: InetSocketAddress, pin: String, text: String, token: String?): String = safely {
        require(pinFormat.matches(pin)) { "请先核对电脑指纹" }
        require(text.length <= LAN_LIMIT) { "同步内容超过 32 MiB，请分批同步" }
        val payload = text.toByteArray(Charsets.UTF_8)
        require(payload.size <= LAN_LIMIT) { "同步内容超过 32 MiB，请分批同步" }
        val host = endpoint.address.hostAddress
        val trust = LedgerTrust(pin)
        // This verifier authenticates the exact certificate instead of a DNS name. Never follow a
        // redirect, consult a proxy or silently retry a POST that could already have been applied.
        val client = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    if (hostname == host) listOf(endpoint.address) else throw UnknownHostException()
            })
            .sslSocketFactory(trust.context.socketFactory, trust)
            .hostnameVerifier { name, session ->
                name == host && (session.peerCertificates.singleOrNull() as? X509Certificate)
                    ?.let(::lanFingerprint) == pin
            }
            .connectionSpecs(listOf(ConnectionSpec.RESTRICTED_TLS))
            .protocols(listOf(Protocol.HTTP_1_1))
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(5, TimeUnit.SECONDS).writeTimeout(45, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS).callTimeout(100, TimeUnit.SECONDS).build()
        val path = if (token == null) LAN_PAIR_PATH else LAN_SYNC_PATH
        val request = Request.Builder().url("https://${endpoint.display()}$path")
            .header("Accept-Encoding", "identity").header("Connection", "close")
            .header("X-Ledger-Protocol", "1").header("Cache-Control", "no-store")
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .post(payload.toRequestBody("application/octet-stream".toMediaType())).build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200) throw IOException(when (response.code) {
                401 -> "配对已失效，请重新配对"
                403 -> "配对码不正确，请核对电脑显示"
                410 -> "配对码失效，请在电脑上生成新码"
                413 -> "同步内容超过 32 MiB，请分批同步"
                429 -> "电脑正在同步，请稍后重试"
                400, 422 -> "同步内容无法读取，请检查两端版本"
                else -> "电脑端未完成请求，请稍后重试"
            })
            val body = response.body ?: throw IOException("电脑响应为空")
            val limit = if (token == null) 128 else LAN_LIMIT
            if (body.contentLength() !in 0L..limit.toLong() || response.header("Content-Encoding") != null)
                throw IOException("电脑响应长度或格式不符")
            body.bytes().decodeToString(throwOnInvalidSequence = true)
        }
    }

    private inline fun <T> safely(block: () -> T): T = try {
        block()
    } catch (_: SSLException) {
        throw IOException("电脑证书不匹配或已过期。请核对指纹，确认无误后重新配对。")
    } catch (_: SocketTimeoutException) {
        throw IOException("连接超时，请检查电脑端服务和局域网")
    } catch (_: SocketException) {
        throw IOException("无法连接电脑，请检查局域网、端口和防火墙")
    }

    /** UDP carries only a fresh challenge and a port. Never trust its replies for authentication. */
    fun discover(timeoutMillis: Int = 1500): List<String> {
        val endpoints = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }
            .filter { isLanAddress(it.address) }
            .mapNotNull { it.broadcast?.takeIf { b -> isLanAddress(b) } }
            .distinct().map { InetSocketAddress(it, LAN_PORT) }
        return discover(endpoints, timeoutMillis)
    }

    fun discoverAt(address: String, timeoutMillis: Int = 1500): List<String> =
        discover(listOf(parseEndpoint(address)), timeoutMillis)

    private fun discover(targets: List<InetSocketAddress>, timeoutMillis: Int): List<String> {
        require(timeoutMillis in 1..10000)
        if (targets.isEmpty()) return emptyList()
        val nonce = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        val challenge = "$LAN_DISCOVERY $nonce"
        val payload = challenge.toByteArray(Charsets.US_ASCII)
        val found = linkedSetOf<String>()
        val direct = targets.size == 1 && targets.first().address.isLoopbackAddress
        DatagramSocket().use { socket ->
            socket.broadcast = true
            for (target in targets) try {
                socket.send(DatagramPacket(payload, payload.size, target))
            } catch (_: IOException) { /* A virtual adapter can disappear during discovery. */ }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis.toLong())
            val buffer = ByteArray(100)
            while (found.size < 16) {
                val left = deadline - System.nanoTime()
                if (left <= 0) break
                socket.soTimeout = TimeUnit.NANOSECONDS.toMillis(left).coerceAtLeast(1).toInt()
                val reply = DatagramPacket(buffer, buffer.size)
                try { socket.receive(reply) } catch (_: SocketTimeoutException) { break }
                if (!isLanAddress(reply.address, direct) || targets.none { it.port == reply.port }) continue
                val value = String(buffer, 0, reply.length, Charsets.US_ASCII)
                if (!value.startsWith("$challenge ")) continue
                val port = value.removePrefix("$challenge ").toIntOrNull() ?: continue
                if (port in 1..65535) found += InetSocketAddress(reply.address, port).display()
            }
        }
        return found.sorted()
    }
}
