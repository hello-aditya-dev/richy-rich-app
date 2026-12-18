package io.github.helloadityadev.richyrich

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * The Richy Rich application (backlog 2.1). Hilt wiring lives at the app
 * level only (APPLICATION_STRUCTURE.md § DI): features receive interfaces
 * via constructors, `core:domain` stays framework-free.
 */
@HiltAndroidApp
class RichyRichApplication : Application()
