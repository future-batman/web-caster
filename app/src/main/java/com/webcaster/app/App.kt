package com.webcaster.app

import android.app.Application
import com.apyaar.castcore.cast.CastHub

/** Keeps the TV connection alive while you use other apps. */
class App : Application() {
    val castHub: CastHub by lazy { CastHub(this) }
}
