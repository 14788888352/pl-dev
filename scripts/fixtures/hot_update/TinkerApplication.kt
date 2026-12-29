package com.tencent.tinker.loader.app
class TinkerApplication : android.app.Application() {
    fun getTinkerFlags(): Int = 7
    fun onBaseContextAttached(context: android.content.Context, startElapsedTime: Long, startCpuTime: Long) {}
}
