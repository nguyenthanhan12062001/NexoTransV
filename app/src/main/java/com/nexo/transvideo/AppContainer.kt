package com.nexo.transvideo

import android.content.Context
import com.nexo.transvideo.core.common.DefaultDispatcherProvider
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.AndroidMediaProcessor
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.NativeLlmTranslationGateway
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.ipc.NativeWorkerClient
import com.nexo.transvideo.core.speech.ipc.RemoteHardwareProbeGateway
import com.nexo.transvideo.core.speech.ipc.RemoteLlmTranslationGateway
import com.nexo.transvideo.core.speech.ipc.RemoteNativeWorkerClient
import com.nexo.transvideo.core.speech.ipc.RemoteTtsEngine
import com.nexo.transvideo.core.speech.ipc.RemoteVadAsrEngine
import com.nexo.transvideo.core.translate.OfflineLlamaTranslationEngine
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.impl.DefaultDubbingRepository
import com.nexo.transvideo.feature.dubbing.impl.JsonProjectStorage
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.models.impl.DefaultModelCatalogRepository
import com.nexo.transvideo.feature.settings.api.AppAboutInfo
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import com.nexo.transvideo.feature.settings.impl.DataStoreSettingsRepository
import com.nexo.transvideo.service.AndroidPipelineLifecycleNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import java.io.File

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val dispatchers: DispatcherProvider = DefaultDispatcherProvider()
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.io)

    val nativeWorkerClient: NativeWorkerClient = RemoteNativeWorkerClient(appContext)
    val hardwareProbe: HardwareProbeGateway = RemoteHardwareProbeGateway(nativeWorkerClient)
    val vadAsrEngine: VadAsrEngine = RemoteVadAsrEngine(nativeWorkerClient)
    val llmGateway: NativeLlmTranslationGateway = RemoteLlmTranslationGateway(nativeWorkerClient)
    val translationEngine: TranslationEngine = OfflineLlamaTranslationEngine(llmGateway, dispatchers)
    val ttsEngine: TtsEngine = RemoteTtsEngine(nativeWorkerClient)
    val mediaProcessor: MediaProcessor = AndroidMediaProcessor(appContext, dispatchers)

    val modelCatalogRepository: ModelCatalogRepository = DefaultModelCatalogRepository(
        context = appContext,
        hardwareProbe = hardwareProbe,
        dispatchers = dispatchers,
    )

    val settingsRepository: SettingsRepository = DataStoreSettingsRepository(
        context = appContext,
        dispatchers = dispatchers,
        scope = applicationScope,
    )

    val aboutInfo: AppAboutInfo = AppAboutInfo(
        appName = appContext.getString(R.string.app_name),
        authorName = "Nguyen Thanh An",
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
    )

    private val projectStorage = JsonProjectStorage(
        projectsRootDir = File(appContext.filesDir, "nexo_projects"),
    )

    private val pipelineNotifier: PipelineLifecycleNotifier = AndroidPipelineLifecycleNotifier(appContext)
    private val ocrGateway = PaddleOcrSubtitleGateway(
        context = appContext,
        modelCatalog = modelCatalogRepository,
        dispatchers = dispatchers,
    )

    val dubbingRepository: DubbingRepository = DefaultDubbingRepository(
        context = appContext,
        storage = projectStorage,
        mediaProcessor = mediaProcessor,
        vadAsrEngine = vadAsrEngine,
        translationEngine = translationEngine,
        ttsEngine = ttsEngine,
        hardwareProbe = hardwareProbe,
        modelCatalog = modelCatalogRepository,
        dispatchers = dispatchers,
        pipelineNotifier = pipelineNotifier,
        backgroundScope = applicationScope,
        settingsRepository = settingsRepository,
        ocrGateway = ocrGateway,
    )
}
