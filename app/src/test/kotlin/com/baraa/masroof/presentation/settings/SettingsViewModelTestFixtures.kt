package com.baraa.masroof.presentation.settings

import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.logging.AppLogService

internal object SettingsViewModelTestFixtures {
    const val APP_VERSION: String = "0.2.1"

    fun appLogService(): AppLogService =
        AppLogService(ApplicationProvider.getApplicationContext())
}
