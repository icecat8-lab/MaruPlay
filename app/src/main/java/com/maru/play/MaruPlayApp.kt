package com.maru.play

import android.app.Application

class MaruPlayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Core.init(this)
        Thread({ Core.warmUp() }, "maru-warmup").start()
    }
}
