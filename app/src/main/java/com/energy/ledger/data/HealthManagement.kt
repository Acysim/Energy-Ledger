package com.energy.ledger.data

/** SDK action first. Some vendor builds expose only one of the two Settings entry points. */
internal const val HEALTH_SETTINGS_HELP =
    "未能打开健康连接。请在系统设置中搜索「健康连接」或「Health Connect」，进入「应用权限」。若找不到，可安装或更新健康连接，或使用下方手机计步。"

internal fun launchHealthManagement(sdkAction: String, api: Int, launch: (String) -> Unit): Boolean {
    val actions = linkedSetOf(sdkAction)
    if (api >= 34) actions += "android.health.connect.action.HEALTH_HOME_SETTINGS"
    actions += "androidx.health.ACTION_HEALTH_CONNECT_SETTINGS"
    return actions.any { action ->
        try { launch(action); true } catch (_: RuntimeException) { false }
    }
}

/** A system grant alone must not silently re-enable a connection the user turned off in this app. */
internal suspend fun resumeHealth(
    prefs: HealthPrefs,
    fromManagement: Boolean,
    inspect: suspend () -> HealthAccess,
    enable: suspend () -> Unit,
    display: (HealthAccess, String?) -> Unit,
    sync: suspend () -> Unit
) {
    val access = inspect()
    val granted = access.service == HealthService.AVAILABLE && prefs.metrics.any { it in access.grants }
    val activate = fromManagement && granted && !prefs.connect
    if (activate) enable()
    val hint = when {
        !fromManagement -> null
        access.service != HealthService.AVAILABLE -> HEALTH_SETTINGS_HELP
        prefs.metrics.isEmpty() -> "请先在下方选择读取范围。"
        !granted -> "尚未允许精力账本读取所选项目。请在健康连接的「应用权限」中允许读取，或使用下方授权按钮。"
        else -> null
    }
    display(access, hint)
    if ((granted && (prefs.connect || activate)) || access.useCounter(prefs)) sync()
}
