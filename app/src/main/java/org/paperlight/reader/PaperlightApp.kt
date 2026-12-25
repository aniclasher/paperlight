package org.paperlight.reader

import android.app.Application
import org.paperlight.reader.data.BookDatabase
import org.paperlight.reader.data.CoverCache
import org.paperlight.reader.data.PrefsManager
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class PaperlightApp : Application() {

    lateinit var prefs: PrefsManager
        private set
    lateinit var db: BookDatabase
        private set
    lateinit var coverCache: CoverCache
        private set
    lateinit var ioExecutor: ExecutorService
        private set
    lateinit var layoutExecutor: ExecutorService
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = PrefsManager(this)
        db = BookDatabase(this)
        coverCache = CoverCache(this, prefs)
        // Small bounded pool avoids spawning lots of threads on low-RAM/low-core devices
        ioExecutor = Executors.newFixedThreadPool(3)
        // Dedicated single-thread executor for off-UI-thread StaticLayout builds
        layoutExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_MODERATE || level >= TRIM_MEMORY_BACKGROUND) {
            coverCache.evictAll()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        coverCache.evictAll()
    }

    companion object {
        lateinit var instance: PaperlightApp
            private set
    }
}
