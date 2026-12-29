package com.energy.ledger.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException

internal interface KeySource {
    fun load(alias: String): SecretKey
    fun reset(alias: String)
}

private object AndroidKeys : KeySource {
    private fun store() = try {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    } catch (e: IOException) {
        // This I/O is the platform keystore service. Private file/DataStore I/O must still surface.
        throw GeneralSecurityException("设备密钥服务不可用", e)
    }
    override fun load(alias: String): SecretKey {
        (store().getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }
    override fun reset(alias: String) = store().deleteEntry(alias)
}

// Only used if both Android Keystore attempts fail. Per-install random keys are kept in
// noBackupFilesDir. Neither these keys nor their ciphertext are part of ledger exports.
internal class PrivateKeys(private val directory: File) : KeySource {
    override fun load(alias: String): SecretKey {
        val path = File(directory, alias)
        if (!path.exists()) {
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val temp = File.createTempFile("byok-", ".tmp", directory)
            try {
                FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
                Files.move(temp.toPath(), path.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } finally {
                temp.delete()
            }
        }
        if (path.length() != 32L) throw GeneralSecurityException("本地加密密钥长度异常")
        return SecretKeySpec(path.readBytes(), "AES")
    }
    override fun reset(alias: String) {
        Files.deleteIfExists(File(directory, alias).toPath())
    }
}

private const val LEGACY_ALIAS = "energy-ledger-byok-v2"
private const val DEVICE = "device:"
private const val PRIVATE = "private:"

private fun seal(secret: SecretKey, value: String, binding: String): String {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, secret)
    cipher.updateAAD(binding.toByteArray())
    val ciphertext = cipher.doFinal(value.toByteArray())
    if (cipher.iv.size != 12) throw GeneralSecurityException("设备未提供标准 GCM 随机数")
    return Base64.getEncoder().encodeToString(cipher.iv + ciphertext)
}

private fun open(secret: SecretKey, value: String, binding: String): String {
    val bytes = try {
        Base64.getDecoder().decode(value)
    } catch (e: IllegalArgumentException) {
        throw GeneralSecurityException("密钥密文已损坏", e)
    }
    if (bytes.size < 29) throw GeneralSecurityException("密钥密文不完整")
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, bytes, 0, 12))
    cipher.updateAAD(binding.toByteArray())
    return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
}

/** Keep the large sync cursor out of Keystore IPC. Only the per-write AES key goes to Keystore. */
internal class LanVault(private val hardware: KeySource = AndroidKeys) {
    private val alias = "energy-ledger-lan-v1"

    fun encrypt(json: String): Pair<String, String> {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val wrapped = seal(hardware.load(alias), Base64.getEncoder().encodeToString(bytes), alias)
        return wrapped to seal(SecretKeySpec(bytes, "AES"), json, alias)
    }

    fun decrypt(wrapped: String, ciphertext: String): String {
        val bytes = Base64.getDecoder().decode(open(hardware.load(alias), wrapped, alias))
        return open(SecretKeySpec(bytes, "AES"), ciphertext, alias)
    }

    fun forget() = hardware.reset(alias)
}

// Preserve the v2 wire format for migration fixtures. New writes always use an isolated alias.
internal object Vault {
    fun encrypt(value: String, endpoint: String, fixture: KeySource? = null) =
        seal((fixture ?: AndroidKeys).load(LEGACY_ALIAS), value, endpoint)
}

private fun Exception.recoverable(): Boolean {
    if (this is CancellationException) return false
    return generateSequence<Throwable>(this) { it.cause }.take(8).any {
        it is GeneralSecurityException || it is ProviderException || it is SecurityException ||
            it is IllegalStateException || it is UnsupportedOperationException ||
            it.javaClass.simpleName in setOf("KeyStoreException", "InvalidProtocolBufferException")
    }
}

internal class CredentialVault(
    private val hardware: KeySource = AndroidKeys,
    private val fallback: KeySource? = null
) {
    private fun alias(provider: ApiProvider) = "energy-ledger-byok-v3-" + provider.id
    fun legacy(value: String) = !value.startsWith(DEVICE) && !value.startsWith(PRIVATE)

    /** After one fresh read, a still inaccessible credential needs the user's replacement key. */
    fun read(provider: ApiProvider, value: String, binding: String): String {
        val local = value.startsWith(PRIVATE)
        val keys = if (local) requireNotNull(fallback) else hardware
        val name = if (legacy(value)) LEGACY_ALIAS else alias(provider)
        fun decrypt() = open(keys.load(name), value.substringAfter(':'), binding)
        return try {
            decrypt()
        } catch (e: Exception) {
            if (!e.recoverable()) throw e
            try {
                decrypt()
            } catch (retry: Exception) {
                if (!retry.recoverable()) throw retry
                throw UnreadableCredential(retry)
            }
        }
    }

    /** Called only after the damaged slot has been removed. The legacy alias may be shared. */
    fun reset(provider: ApiProvider, value: String, shared: Boolean) {
        if (shared) return
        val keys = if (value.startsWith(PRIVATE)) fallback ?: return else hardware
        val name = if (legacy(value)) LEGACY_ALIAS else alias(provider)
        try {
            keys.reset(name)
            keys.load(name)
        } catch (e: Exception) {
            if (!e.recoverable()) throw e
            // The next save will verify a fresh key or use the private backend.
        }
    }

    /** Do a complete round-trip before committing, including re-opening the key by alias. */
    fun write(provider: ApiProvider, value: String, binding: String): String {
        val name = alias(provider)
        fun verified(source: KeySource): String {
            val sealed = seal(source.load(name), value, binding)
            if (open(source.load(name), sealed, binding) != value)
                throw GeneralSecurityException("加密校验未通过")
            return sealed
        }
        return try {
            DEVICE + verified(hardware)
        } catch (e: Exception) {
            if (!e.recoverable()) throw e
            try {
                hardware.reset(name)
                DEVICE + verified(hardware)
            } catch (retry: Exception) {
                if (!retry.recoverable() || fallback == null) throw retry
                val sealed = try {
                    verified(fallback)
                } catch (local: GeneralSecurityException) {
                    fallback.reset(name)
                    verified(fallback)
                }
                PRIVATE + sealed
            }
        }
    }
}

internal class UnreadableCredential(cause: Exception) : GeneralSecurityException("需要重新填写 API Key", cause)

internal fun Throwable.storageDetails(stage: String, key: String = ""): String {
    val details = generateSequence(this) { it.cause }.take(4).joinToString(" → ") { error ->
        val message = diagnosticExcerpt(error.message.orEmpty(), key)
        error.javaClass.simpleName + (message?.let { " · $it" } ?: "")
    }
    return "[$stage] $details"
}
