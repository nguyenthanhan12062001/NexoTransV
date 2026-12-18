package com.nexo.transvideo.feature.settings.impl

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.feature.settings.api.ThemeMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DataStoreSettingsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `persists themeMode and audio defaults in DataStore`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Main
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
        }
        val ds = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempFolder.newFolder("ds"), "settings.preferences_pb") },
        )
        val repo = DataStoreSettingsRepository(
            context = context,
            dispatchers = dispatchers,
            dataStore = ds,
            scope = scope,
        )

        repo.setThemeMode(ThemeMode.LIGHT)
        withTimeout(3_000L) {
            repo.settings.first { it.themeMode == ThemeMode.LIGHT }
        }
        assertEquals(ThemeMode.LIGHT, repo.settings.value.themeMode)

        repo.setDefaultTtsEngine(TtsEngineKind.VIENEU_TURBO)
        withTimeout(3_000L) {
            repo.settings.first { it.defaultAudioConfig.ttsEngineKind == TtsEngineKind.VIENEU_TURBO }
        }
        assertEquals(TtsEngineKind.VIENEU_TURBO, repo.settings.value.defaultAudioConfig.ttsEngineKind)
        scope.cancel()
    }
}
