package com.localmind

import android.app.Application
import android.content.ComponentCallbacks2
import com.localmind.core.Diagnostics

/** Holds the app's brain for the whole process, so work continues when the screen is closed. */
class LocalMindApp : Application() {

    private val brainLazy = lazy { MainViewModel(this) }
    val brain: MainViewModel get() = brainLazy.value

    override fun onCreate() {
        super.onCreate()
        Diagnostics.install(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (brainLazy.isInitialized() && level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            brain.onTrimMemory(level)
        }
    }
}
