package dev.tavern.nativechat

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.IOException
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class UpdateCheckerTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val current=ReleaseInfo(BuildConfig.VERSION_NAME.substringBefore('-'),"",null,0)
    private val newer=current.copy(version="99.0.0")
    private fun checker(fetch:suspend ()->ReleaseInfo)=UpdateChecker(app,CoroutineScope(Dispatchers.Unconfined),fetch)

    @Test fun coldStartIgnoresLegacyTimestampWhileForegroundChecksAreThrottled() {
        app.getSharedPreferences("updates",Context.MODE_PRIVATE).edit()
            .putLong("checked",System.currentTimeMillis()).apply()
        var calls=0
        val updates=checker { calls++;current }
        updates.check(startup=true)
        assertTrue(updates.status.contains("自动检查"))
        assertTrue(updates.status.contains("已是最新版本"))
        assertNull(updates.result)
        updates.check(startup=true)
        assertEquals(1,calls)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        updates.check(startup=true)
        assertEquals(2,calls)
        val restarted=checker { calls++;newer }
        restarted.check(startup=true)
        assertEquals(3,calls)
        assertEquals(newer,restarted.result)
    }

    @Test fun offlineStartDoesNotSuppressTheNextAttempt() {
        var calls=0
        val updates=checker { if(++calls==1)throw IOException() else newer }
        updates.check(startup=true)
        assertFalse(updates.checking)
        assertTrue(updates.status.contains("失败"))
        assertTrue(updates.error.isEmpty())
        assertNull(updates.result)
        updates.check(startup=true)
        assertEquals(2,calls)
        assertEquals(newer,updates.result)
        assertFalse(updates.status.contains("失败"))
    }

    @Test fun disabledSettingPersistsAndManualCheckStillWorks() {
        checker { error("unexpected") }.setAuto(false)
        var calls=0
        val updates=checker { calls++;current }
        updates.check(startup=true)
        assertEquals(0,calls)
        updates.check()
        assertEquals(current,updates.result)
        assertTrue(updates.status.contains("手动检查"))
        assertEquals(1,calls)
    }

    @Test fun manualCheckJoinsPendingStartupAndIgnoresCooldown() {
        val reply=CompletableDeferred<ReleaseInfo>()
        var calls=0
        val updates=checker { calls++;reply.await() }
        updates.check(startup=true)
        assertTrue(updates.checking)
        updates.check()
        reply.complete(current)
        assertEquals(1,calls)
        assertEquals(current,updates.result)
        updates.result=null
        updates.check()
        assertEquals(2,calls)
        assertEquals(current,updates.result)
    }
}
