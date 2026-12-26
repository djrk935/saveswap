package dev.saveswap.app.engine

import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StagedTest {
    @Test
    fun aCopyFinishedAfterBackIsDeleted() = runBlocking {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val job = launch {
            staged {
                reading.countDown()
                release.await(5, TimeUnit.SECONDS)
                Closeable { closed.countDown() }
            }
        }
        withContext(Dispatchers.IO) { reading.await(5, TimeUnit.SECONDS) }
        // Back while the pick is still being copied: the copy finishes after its screen is gone.
        job.cancel()
        release.countDown()
        job.join()
        assertTrue("the finished copy was left in the cache", withContext(Dispatchers.IO) { closed.await(5, TimeUnit.SECONDS) })
    }

    @Test
    fun aCopyFinishedInTimeIsKept() = runBlocking {
        var closed = false
        staged { Closeable { closed = true } }
        assertFalse(closed)
    }
}
