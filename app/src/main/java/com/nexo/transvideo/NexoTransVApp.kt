package com.nexo.transvideo

import android.app.Application

class NexoTransVApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
