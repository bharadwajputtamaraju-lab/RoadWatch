package com.roadwatch.app.auto

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import com.roadwatch.app.service.DashcamController

/**
 * Global zero-screen Android Auto projection observer.
 *
 * Uses AndroidX Car App Library's [CarConnection] LiveData so RoadWatch detects USB/Wireless
 * Android Auto projection even when Google Maps + Music occupy 100% of the car display and
 * the RoadWatch Car UI has never been opened (or was closed to return to Maps).
 */
object AndroidAutoConnectionMonitor {

    @Volatile
    private var started: Boolean = false

    @Volatile
    private var lastProjected: Boolean = false

    internal fun isCarProjected(connectionType: Int): Boolean {
        return connectionType == CarConnection.CONNECTION_TYPE_PROJECTION ||
            connectionType == CarConnection.CONNECTION_TYPE_NATIVE
    }

    fun start(context: Context) {
        if (started) return
        started = true
        val appContext = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            runCatching {
                val connection = CarConnection(appContext)
                val observer = Observer<Int> { state ->
                    val projected = isCarProjected(state)
                    if (projected != lastProjected) {
                        lastProjected = projected
                        DashcamController.setAndroidAutoConnected(appContext, projected)
                    }
                }
                connection.type.observeForever(observer)
            }
        }
    }
}
