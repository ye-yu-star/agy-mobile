package com.agymobile.runtime

import android.content.Context
import android.content.ContextWrapper
import com.agymobile.contract.ForegroundServiceState
import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidAgyForegroundServiceControllerTest {

    @Test
    fun `syncState and stopService update stateFlow and dispatch foreground service transitions`() {
        val recordedEvents = mutableListOf<String>()
        val dispatcher = object : ForegroundServiceIntentDispatcher {
            override fun startOrUpdate(context: Context, state: ForegroundServiceState): Result<Unit> {
                recordedEvents.add("START:$state")
                return Result.success(Unit)
            }

            override fun stop(context: Context): Result<Unit> {
                recordedEvents.add("STOP")
                return Result.success(Unit)
            }
        }

        val fakeContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
        }

        val controller = AndroidAgyForegroundServiceController(
            context = fakeContext,
            dispatcher = dispatcher,
            useSharedBridge = false,
        )

        assertEquals(ForegroundServiceState.Stopped, controller.serviceState.value)

        controller.syncState(ForegroundServiceState.ActiveIdle)
        assertEquals(ForegroundServiceState.ActiveIdle, controller.serviceState.value)

        val streaming = ForegroundServiceState.StreamingTurn(turnNumber = 3, summary = "Running tools")
        controller.syncState(streaming)
        assertEquals(streaming, controller.serviceState.value)

        controller.syncState(ForegroundServiceState.Stopped)
        assertEquals(ForegroundServiceState.Stopped, controller.serviceState.value)

        controller.stopService()
        assertEquals(ForegroundServiceState.Stopped, controller.serviceState.value)

        assertEquals(
            listOf(
                "START:${ForegroundServiceState.ActiveIdle}",
                "START:$streaming",
                "STOP",
                "STOP",
            ),
            recordedEvents,
        )
    }
}
