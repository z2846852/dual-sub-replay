package com.kienhoang.dualsubreplay.listening

/** Raw attempts are retained; the reviewed upload only sends the IDs approved at confirmation. */
internal object ListeningSyncPolicy {
    const val RETRY_AFTER_FAILURE_MS = 5 * 60 * 1000L

    /** Success, not launch/attempt, consumes a daily sync; manual refresh can retry sooner. */
    fun dailySyncDue(today: String, successDay: String?, lastFailedAt: Long, now: Long, automatic: Boolean): Boolean {
        if (successDay == today) return false
        val elapsed = now - lastFailedAt
        return !automatic || lastFailedAt <= 0 || elapsed < 0 || elapsed >= RETRY_AFTER_FAILURE_MS
    }

    fun mayUpload(synced: Boolean): Boolean = !synced

    /** A rapid repeat of an unchanged answer is not a new independent attempt. */
    fun rapidRepeat(previous: String, current: String): Boolean =
        runCatching {
            val elapsed = java.time.Duration.between(
                java.time.OffsetDateTime.parse(previous),
                java.time.OffsetDateTime.parse(current),
            )
            !elapsed.isNegative && elapsed <= java.time.Duration.ofSeconds(30)
        }.getOrDefault(false)

    fun approved(id: String, approvedIds: Set<String>): Boolean = id in approvedIds

    fun remoteCollection(type: String): String =
        if (type == "recall_insight") "insights" else "events"

    fun eventMonth(createdAt: String): String? =
        createdAt.take(7).takeIf { it.matches(Regex("\\d{4}-\\d{2}")) }

    fun validDeviceId(id: String): Boolean = id.matches(Regex("[0-9a-fA-F-]{36}"))

    fun rawPath(date: String, id: String): String {
        require(date.matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
        require(id.matches(Regex("[0-9a-fA-F-]{36}")))
        return "data/raw_inbox/" + date + "/" + id + ".json"
    }

    fun errorKey(eventId: String, expectedWord: String): String =
        eventId + ":" + expectedWord.lowercase(java.util.Locale.ROOT)
}
