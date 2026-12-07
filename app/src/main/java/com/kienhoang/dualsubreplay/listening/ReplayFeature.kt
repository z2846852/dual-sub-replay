package com.kienhoang.dualsubreplay.listening

import com.z2846852.mykit.FeatureUsage

/** Stable denominator: one explicit visit or start, no per-sentence/edit/automatic callback counts. */
internal enum class ReplayFeature(val label: String, private val usageKey: String) : FeatureUsage.Feature {
    CORE_WORDS("360 高频词", "open_360_course"),
    DICTIONARY("词表与词典", "open_dictionary"),
    RECALL("听力复述", "open_listening_practice"),
    REVIEW("复习与专项", "open_review"),
    VIDEO("视频学习入口", "open_video_learning"),
    TRANSLATE("中英互译", "open_translation");

    override fun key(): String = usageKey
}
