package dev.kirk.bbqwatch

import android.app.Application
import dev.kirk.bbqwatch.data.BbqRepository

class BbqApp : Application() {
    override fun onCreate() {
        super.onCreate()
        BbqRepository.init(this)
    }
}
