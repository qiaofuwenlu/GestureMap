package com.gesturemap.spatial.platform

import android.app.Application
import com.gesturemap.spatial.mainApp
import com.pico.spatial.ui.foundation.dsl.launch

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppContext.app = applicationContext
        launch(::mainApp)
    }
}
