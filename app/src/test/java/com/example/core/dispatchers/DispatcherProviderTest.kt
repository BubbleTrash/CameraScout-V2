package com.example.core.dispatchers

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TestDispatcherProvider(
    val testDispatcher: TestDispatcher = StandardTestDispatcher()
) : DispatcherProvider {
    constructor(scheduler: TestCoroutineScheduler) : this(StandardTestDispatcher(scheduler))

    override val main: CoroutineDispatcher get() = testDispatcher
    override val default: CoroutineDispatcher get() = testDispatcher
    override val io: CoroutineDispatcher get() = testDispatcher
}

@OptIn(ExperimentalCoroutinesApi::class)
class DispatcherProviderTest {

    @Test
    fun defaultDispatcherProvider_exposesStandardDispatchersAndTracksDynamicSetMain() = runTest {
        val testMain = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testMain)
        try {
            assertSame(Dispatchers.Default, DefaultDispatcherProvider.default)
            assertSame(Dispatchers.IO, DefaultDispatcherProvider.io)
            assertSame(Dispatchers.Main, DefaultDispatcherProvider.main)

            var executedOnMain = false
            withContext(DefaultDispatcherProvider.main) {
                executedOnMain = true
            }
            assertEquals(true, executedOnMain)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun testDispatcherProvider_runsAllDispatchersDeterministicallyOnSharedScheduler() = runTest {
        val provider = TestDispatcherProvider(testScheduler)
        val completed = mutableListOf<String>()

        launch(provider.main) { completed += "main" }
        launch(provider.default) { completed += "default" }
        launch(provider.io) { completed += "io" }

        assertEquals(emptyList<String>(), completed)
        advanceUntilIdle()
        assertEquals(listOf("main", "default", "io"), completed)
    }
}
