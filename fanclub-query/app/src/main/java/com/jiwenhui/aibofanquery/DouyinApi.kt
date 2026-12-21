package com.jiwenhui.aibofanquery

data class FanQueryResult(
    val uid: String,
    val nickname: String,
    val uniqueId: String,
    val secUid: String,
    val isMember: Boolean,
    val level: Int?,
    val clubName: String,
    val joinedDays: Int?,
    val consecutiveSignDays: Int?,
    val lightMedalCount: Int?,
    val badgeStatus: Int?,
    val payLevel: Int?,
    val totalDiamonds: String?,
    val checkedAtMillis: Long
)

class QueryException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Static display metadata only. The actual target anchor UID is resolved from Douyin at runtime. */
object DouyinApi {
    const val ANCHOR_NAME = "旭旭宝宝"
    const val ANCHOR_DOUYIN_ID = "renyixu1989"
}
