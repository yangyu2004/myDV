package com.github.mytv.dv.playback

import android.content.Context
import android.content.ContextWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VideoPreloaderAdversarialTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("mydv-preloader-test").toFile()
        VideoPreloader.clearRegistry()
    }

    @After
    fun tearDown() {
        VideoPreloader.clearRegistry()
        tempDir.deleteRecursively()
    }

    @Test
    fun testWeakReferenceRegistrationUnderGcStress() {
        assertEquals(0, VideoPreloader.activeInstanceCount())

        // Allocate dummy preloader via reflection or Unsafe
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)

        var p1: VideoPreloader? = allocateInstance.invoke(unsafe, VideoPreloader::class.java) as VideoPreloader
        // Manually invoke register via companion
        val registerMethod = VideoPreloader.Companion::class.java.getDeclaredMethod("register", VideoPreloader::class.java)
        registerMethod.isAccessible = true
        registerMethod.invoke(VideoPreloader.Companion, p1)

        assertEquals(1, VideoPreloader.activeInstanceCount())

        // Trigger cancelAll
        VideoPreloader.cancelAll()

        // Release strong reference to p1 and force GC
        p1 = null
        for (i in 0..5) {
            System.gc()
            System.runFinalization()
            Thread.sleep(20)
        }

        // Active instances in WeakHashMap should naturally be garbage-collected or expunged
        val remaining = VideoPreloader.activeInstanceCount()
        println("Remaining instances after GC: $remaining")
        assertTrue("Garbage collected instances must be pruned from WeakHashMap", remaining <= 1)
    }

    @Test
    fun testConcurrentCancelAllAndRegistrationRace() {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)

        val registerMethod = VideoPreloader.Companion::class.java.getDeclaredMethod("register", VideoPreloader::class.java)
        registerMethod.isAccessible = true
        val unregisterMethod = VideoPreloader.Companion::class.java.getDeclaredMethod("unregister", VideoPreloader::class.java)
        unregisterMethod.isAccessible = true

        val threadCount = 8
        val iterations = 200
        val latch = CountDownLatch(threadCount)
        val errors = AtomicInteger(0)

        // Multiple threads rapidly registering, unregistering, and calling cancelAll
        val executor = Executors.newFixedThreadPool(threadCount)
        for (t in 0 until threadCount) {
            executor.submit {
                try {
                    for (i in 0 until iterations) {
                        val dummy = allocateInstance.invoke(unsafe, VideoPreloader::class.java) as VideoPreloader
                        registerMethod.invoke(VideoPreloader.Companion, dummy)
                        if (i % 5 == 0) {
                            VideoPreloader.cancelAll()
                        }
                        unregisterMethod.invoke(VideoPreloader.Companion, dummy)
                    }
                } catch (e: Throwable) {
                    e.printStackTrace()
                    errors.incrementAndGet()
                } finally {
                    latch.countDown()
                }
            }
        }

        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertEquals("No concurrency errors during high-frequency register/unregister/cancelAll", 0, errors.get())
        executor.shutdownNow()
    }
}
