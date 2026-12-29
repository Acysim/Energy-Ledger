package com.energy.ledger.data

import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Explicit allowlist. Never serialize a DataStore, API configuration or diagnostic object.
@Serializable
data class BackupPreferences(
    val bubble: Boolean,
    @SerialName("prefer_no_thinking") val preferNoThinking: Boolean,
    val collection: CollectionPrefs,
    @SerialName("avatar_path") val avatarPath: String?,
    @SerialName("avatar_jpeg") val avatarJpeg: String?,
    @SerialName("use_vector") val useVector: Boolean,
    @SerialName("update_sources") val updateSources: List<String>,
    @SerialName("auto_check") val autoCheck: Boolean,
    @SerialName("silent_restore") val silentRestore: Boolean,
    val reminders: ReminderPrefs? = null
) {
    fun validate() {
        reminders?.validate()
        require(updateSources.all(::portableSource))
        require(avatarPath == if (avatarJpeg == null) null else AVATAR)
        if (avatarJpeg != null) {
            require(avatarJpeg.length in 4..1_500_000)
            val bytes = Base64.getDecoder().decode(avatarJpeg)
            require(bytes.size >= 4 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte())
        }
        with(collection) {
            require(start in 0..1439 && end in 0..1439 && start != end && buffer in 0..60)
        }
    }

    companion object {
        const val AVATAR = "companion_avatar.jpg"
        fun portableSource(value: String): Boolean {
            val url = value.toHttpUrlOrNull() ?: return false
            return value.none { it.isISOControl() } && url.isHttps && url.username.isEmpty() &&
                url.password.isEmpty() && url.query == null && url.fragment == null
        }
    }
}
