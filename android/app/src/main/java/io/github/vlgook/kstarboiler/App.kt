package io.github.vlgook.kstarboiler

import android.app.Application
import com.google.android.material.color.DynamicColors

/** Material You: на Android 12+ кольори всіх екранів беруться зі шпалер телефона. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
