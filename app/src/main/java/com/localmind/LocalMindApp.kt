package com.localmind

import android.app.Application

/** Holds the app's brain for the whole process, so work continues when the screen is closed. */
class LocalMindApp : Application() {
    val brain: MainViewModel by lazy { MainViewModel(this) }
}
