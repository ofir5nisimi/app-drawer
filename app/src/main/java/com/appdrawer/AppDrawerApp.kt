package com.appdrawer

import android.app.Application
import com.appdrawer.data.AppSettings
import com.appdrawer.work.UpdateCheckWorker

class AppDrawerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        UpdateCheckWorker.createChannel(this)
        UpdateCheckWorker.schedule(this, AppSettings(this).autoCheck)
    }
}
