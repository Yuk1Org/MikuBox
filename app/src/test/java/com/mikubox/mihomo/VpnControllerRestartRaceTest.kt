package com.mikubox.mihomo

import android.app.Application
import android.os.Looper
import com.mikubox.mihomo.service.MikuVpnService
import com.mikubox.mihomo.service.VpnController
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class VpnControllerRestartRaceTest {
    private lateinit var context: Application

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        VpnController.clearPendingRestart()
        setFlag("starting", false)
        setFlag("running", false)
        shadowOf(context).clearStartedServices()
    }

    @After
    fun tearDown() {
        VpnController.clearPendingRestart()
        setFlag("starting", false)
        setFlag("running", false)
        shadowOf(context).clearStartedServices()
    }

    private fun setFlag(name: String, value: Boolean) {
        val field = MikuVpnService::class.java.getDeclaredField(name).apply { isAccessible = true }
        field.setBoolean(null, value)
    }

    @Test
    fun restartDuringStartingToRunningTransitionIsNeverLost() {
        setFlag("starting", true)
        setFlag("running", false)

        val insideTransition = CountDownLatch(1)
        val allowFinishTransition = CountDownLatch(1)
        val restartFinished = AtomicBoolean(false)

        val connectThread = Thread {
            VpnController.markConnectedAndReplayRestart(context) {
                setFlag("starting", false)
                insideTransition.countDown()
                check(allowFinishTransition.await(5, TimeUnit.SECONDS))
                setFlag("running", true)
            }
        }
        connectThread.start()
        assertTrue(insideTransition.await(5, TimeUnit.SECONDS))

        val restartThread = Thread {
            VpnController.restart(context)
            restartFinished.set(true)
        }
        restartThread.start()
        // Wait briefly so the unlocked implementation observes starting=false && running=false.
        Thread.sleep(150)
        allowFinishTransition.countDown()
        connectThread.join(5_000)
        restartThread.join(5_000)
        assertTrue(restartFinished.get())

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        val started = shadowOf(context).nextStartedService
        assertNotNull("Restart racing with tunnel-connected transition must not be dropped", started)
        assertEquals(
            MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_RESTART),
            started!!.action,
        )
    }

    @Test
    fun restartQueuedWhileStartingReplaysOnConnectAndClearCancelsIt() {
        setFlag("starting", true)
        setFlag("running", false)
        VpnController.restart(context)

        VpnController.markConnectedAndReplayRestart(context) {
            setFlag("starting", false)
            setFlag("running", true)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        val replayed = shadowOf(context).nextStartedService
        assertNotNull("Queued restart must replay when tunnel connects", replayed)
        assertEquals(
            MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_RESTART),
            replayed!!.action,
        )

        // Now verify clearPendingRestart() cancels a queued mid-connect restart.
        shadowOf(context).clearStartedServices()
        setFlag("starting", true)
        setFlag("running", false)
        VpnController.restart(context)
        VpnController.clearPendingRestart()
        VpnController.markConnectedAndReplayRestart(context) {
            setFlag("starting", false)
            setFlag("running", true)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        org.junit.Assert.assertNull(
            "Cleared pending restart must not fire on connect",
            shadowOf(context).nextStartedService,
        )
    }
}
