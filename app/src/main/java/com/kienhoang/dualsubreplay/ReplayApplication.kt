package com.kienhoang.dualsubreplay

import android.app.Application
import com.kienhoang.dualsubreplay.data.LearnerData
import com.kienhoang.dualsubreplay.listening.VoiceVisibility
import com.kienhoang.dualsubreplay.data.ReplayCrashLog

class ReplayApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ReplayCrashLog.install(this)
        // Bind assets before any exercise can start the process-wide, one-shot IPA loader.
        LearnerData.useAssets(assets)
        registerActivityLifecycleCallbacks(VoiceVisibility)
    }
}
