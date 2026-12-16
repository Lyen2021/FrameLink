package com.framelink.app

import android.app.Application
import com.framelink.app.logging.FrameLinkCrashHandler
import com.framelink.app.logging.FrameLinkLog

class FrameLinkApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FrameLinkLog.init(this)
        FrameLinkCrashHandler.install()
    }
}
