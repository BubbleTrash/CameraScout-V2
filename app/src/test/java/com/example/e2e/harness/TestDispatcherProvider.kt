package com.example.e2e.harness

import com.example.core.dispatchers.DispatcherProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher

/**
 * Deterministic [DispatcherProvider] backed by [StandardTestDispatcher] (or [UnconfinedTestDispatcher])
 * for reproducible coroutine execution in the E2E suite.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestDispatcherProvider(
    val scheduler: TestCoroutineScheduler = TestCoroutineScheduler(),
    unconfined: Boolean = false
) : DispatcherProvider {

    private val dispatcher: CoroutineDispatcher =
        if (unconfined) UnconfinedTestDispatcher(scheduler) else StandardTestDispatcher(scheduler)

    override val main: CoroutineDispatcher = dispatcher
    override val default: CoroutineDispatcher = dispatcher
    override val io: CoroutineDispatcher = dispatcher
}
