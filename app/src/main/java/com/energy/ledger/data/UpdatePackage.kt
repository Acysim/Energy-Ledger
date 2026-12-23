package com.energy.ledger.data

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.energy.ledger.BuildConfig
import java.io.File

@Suppress("DEPRECATION")
private fun PackageInfo.signers() = if (Build.VERSION.SDK_INT >= 28) {
    signingInfo?.apkContentsSigners
} else signatures

@Suppress("DEPRECATION")
internal fun Context.verifyUpdatePackage(apk: File, release: UpdateManifest) {
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
    val archive = packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
        ?: throw UpdateFailure("安装包无法解析，请确认下载链接直接指向 APK")
    val code = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
    if (archive.packageName != packageName) throw UpdateFailure("安装包不属于精力账本，已阻止安装")
    if (!release.isNewerThan(BuildConfig.VERSION_CODE) || code != release.versionCode.toLong() ||
        archive.versionName != release.versionName
    ) throw UpdateFailure("安装包版本与清单不一致或版本过低，已阻止安装")
    val installed = packageManager.getPackageInfo(packageName, flags).signers()?.toSet()
    if (installed.isNullOrEmpty() || archive.signers()?.toSet() != installed) {
        throw UpdateFailure("签名与当前应用不一致，已阻止安装")
    }
}
