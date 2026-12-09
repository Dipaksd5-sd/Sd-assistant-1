package com.sdassistant

import android.app.Application
import com.sdassistant.di.AppContainer

class SDAssistantApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
