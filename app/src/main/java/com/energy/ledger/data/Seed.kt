package com.energy.ledger.data

import androidx.room.withTransaction
import java.util.UUID

object Seed {
    suspend fun ensure(db: LedgerDatabase, logicalDate: String) = db.withTransaction {
        val dao = db.dao()
        if (dao.profile() == null) insert(dao, logicalDate)
        else {
            // Early v3 builds shipped fewer rules. Preserve any customized or ignored mappings.
            val existing = dao.rules().mapTo(hashSetOf()) { it.packageName }
            val missing = rules(dao.activities()).filter { it.packageName !in existing }
            if (missing.isNotEmpty()) dao.putRules(missing)
        }
    }

    /** Called inside the transaction that creates or resets the ledger. */
    suspend fun insert(dao: LedgerDao, logicalDate: String) {
        val now = System.currentTimeMillis()
        val rows = activities(now)
        dao.putProfile(Profile(onboardingStartDate = logicalDate, updatedAt = now))
        dao.putCompanion(CompanionProfile())
        dao.putActivities(rows)
        dao.putModels(rows.flatMap { models(it, now) })
        dao.putRules(rules(rows))
    }

    fun rules(activities: List<Activity>): List<AppEnergyRule> =
        rulesForIds(activities.filterNot { it.isArchived }.associate { it.code to it.id })

    /** Match by code, then bind the actual local ID even if the activity was renamed or imported. */
    internal fun rulesForIds(ids: Map<String, String>): List<AppEnergyRule> = buildList {
        fun rule(pkg: String, label: String, category: String, code: String, rate: Double, track: String = "drain") {
            ids[code]?.let { add(AppEnergyRule(pkg, label, category, it, track, rate)) }
        }
        rule("tv.danmaku.bili", "哔哩哔哩", "video", "game", 12.0, "restore")
        rule("com.netease.cloudmusic", "网易云音乐", "audio", "game", 10.0, "restore")
        rule("com.tencent.qqmusic", "QQ 音乐", "audio", "game", 10.0, "restore")
        rule("app.podcast.cosmos", "小宇宙", "audio", "game", 10.0, "restore")
        rule("com.tencent.weread", "微信读书", "study", "read", 10.0, "restore")
        rule("com.tencent.mm", "微信", "social", "social", 15.0)
        rule("cn.wps.moffice_eng", "WPS", "work", "work", 18.0)
        rule("com.alibaba.android.rimet", "钉钉", "work", "work", 16.0)
        rule("com.ss.android.lark", "飞书", "work", "work", 16.0)
        rule("notion.id", "Notion", "work", "work", 16.0)
        rule("com.jiongji.andriod.card", "百词斩", "study", "study", 15.0)
        rule("com.tencent.tmgp.sgame", "王者荣耀", "game", "game", 20.0)
        rule("com.tencent.tmgp.pubgmhd", "和平精英", "game", "game", 20.0)
        rule("com.tencent.jkchess", "金铲铲之战", "game", "game", 18.0)
        rule("com.ss.android.ugc.aweme", "抖音", "video", "game", 10.0)
        rule("com.smile.gifmaker", "快手", "video", "game", 10.0)
        rule("com.xingin.xhs", "小红书", "social", "social", 10.0)
    }

    fun activities(now: Long = System.currentTimeMillis()): List<Activity> = buildList {
        fun preset(
            code: String, name: String, minutes: Int, mental: Double, physical: Double, emotional: Double,
            curve: String = "linear", polarity: String = "drain", dual: Boolean = false,
        ) {
            add(
                Activity(
                    id = UUID.nameUUIDFromBytes("energy-ledger:$code".toByteArray()).toString(),
                    code = code, name = name, category = if (dual) "dual" else polarity,
                    defaultPolarity = polarity, isDualAttribute = dual,
                    defaultDurationMin = minutes, durationCurveType = curve,
                    mentalWeight = mental, physicalWeight = physical, emotionalWeight = emotional,
                    isPinnedQuick = size < 6, isBuiltin = true, sortOrder = size, createdAt = now
                )
            )
        }

        preset("study", "学习", 90, 0.85, 0.05, 0.10, "convex_fatigue")
        preset("work", "编程/工作", 60, 0.80, 0.10, 0.10, "convex_fatigue")
        preset("exercise", "运动", 45, 0.10, 0.80, 0.10, dual = true)
        preset("nap", "午休", 25, 0.55, 0.35, 0.10, "inverted_u_recovery", "restore")
        preset("walk", "散步", 30, 0.25, 0.45, 0.30, polarity = "restore", dual = true)
        preset("meal", "吃饭/放松", 30, 0.25, 0.45, 0.30, polarity = "restore")
        preset("math", "数学/高难脑力", 90, 0.90, 0.05, 0.05, "convex_fatigue")
        preset("read", "阅读", 60, 0.80, 0.05, 0.15)
        preset("commute", "通勤/家务", 45, 0.20, 0.65, 0.15)
        preset("social", "社交", 60, 0.25, 0.15, 0.60, dual = true)
        preset("game", "游戏/娱乐", 60, 0.45, 0.10, 0.45, dual = true)
        preset("sleep", "主睡眠", 420, 0.45, 0.40, 0.15, "sleep_cap", "restore")
    }

    fun models(activity: Activity, now: Long = System.currentTimeMillis()): List<ActivityModel> {
        val tracks = if (activity.isDualAttribute) listOf("drain", "restore") else listOf(activity.defaultPolarity)
        return tracks.map { polarity ->
            val drain = polarity == "drain"
            ActivityModel(
                activityId = activity.id, polarity = polarity,
                priorRatePerHour = if (drain) 18.0 else 17.0,
                rateMin = if (drain) 6.0 else 5.0, rateMax = if (drain) 38.0 else 35.0,
                updatedAt = now
            )
        }
    }
}
