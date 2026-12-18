package io.github.helloadityadev.richyrich.app.lock

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Track 2.2 Hilt wiring: [PinVerifierStore] is app-scoped (one lock, one
 * Keystore key); the epoch clock is injectable so cooldown logic is
 * deterministically testable.
 */
@Module
@InstallIn(SingletonComponent::class)
object LockModule {
    @Provides
    @Singleton
    fun providePinVerifierStore(
        @ApplicationContext context: Context,
    ): PinVerifierStore = PinVerifierStore(context)

    /** Injectable clock: epoch millis in production, controllable in tests. */
    @Provides
    @Singleton
    fun provideClock(): () -> Long = { System.currentTimeMillis() }
}

/**
 * Factory bridging the context-dependent store into instrumented tests
 * and previews outside the Hilt graph (the Hilt graph uses [LockModule]).
 */
class LockGateViewModelFactory(
    private val store: PinVerifierStore,
    private val clock: () -> Long,
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return LockGateViewModel(store, clock) as T
    }

    companion object {
        fun default(context: Context): LockGateViewModelFactory =
            LockGateViewModelFactory(PinVerifierStore(context)) { System.currentTimeMillis() }
    }
}
