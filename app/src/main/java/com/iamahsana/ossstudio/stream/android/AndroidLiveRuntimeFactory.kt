package com.iamahsana.ossstudio.stream.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.iamahsana.ossstudio.audio.OssAudioMixerSession
import com.iamahsana.ossstudio.audio.AudioMixerSettingsStore
import com.iamahsana.ossstudio.audio.AudioMixerControlBus
import com.iamahsana.ossstudio.logging.OssLogContext
import com.iamahsana.ossstudio.logging.OssLogLevel
import com.iamahsana.ossstudio.logging.OssLogger
import com.iamahsana.ossstudio.scene.editor.SceneCanvasLayerController
import com.iamahsana.ossstudio.scene.model.SceneProject
import com.iamahsana.ossstudio.scene.model.SceneLayoutMode
import com.iamahsana.ossstudio.scene.model.SceneSourceType
import com.iamahsana.ossstudio.scene.source.screen.ShareScreenLayerController
import com.iamahsana.ossstudio.scene.source.screen.ShareScreenSessionService
import com.iamahsana.ossstudio.stream.AudioStopStatus
import com.iamahsana.ossstudio.stream.LiveSessionController
import com.iamahsana.ossstudio.stream.DualOrientationOutputPlan
import com.iamahsana.ossstudio.stream.DualRtmpDestinationPlan
import com.iamahsana.ossstudio.stream.AndroidDualEncoderCapabilityProbe
import com.iamahsana.ossstudio.scene.model.Scene
import com.iamahsana.ossstudio.stream.rtmp.RtmpStreamSession
import com.iamahsana.ossstudio.stream.rtmp.MultiRtmpStreamSession
import com.iamahsana.ossstudio.stream.rtmp.RtmpDestinationProfile
import com.iamahsana.ossstudio.stream.rtmp.RtmpDestinationProfileStore
import com.pedro.encoder.input.sources.audio.BufferAudioSource
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android adapter joining service-owned MediaProjection, RootEncoder RTMP,
 * independent OSS audio buses, and the Share Screen GL layer.
 *
 * No audio source-mode picker exists: the mixer starts every available core
 * channel and reports unavailable channels independently.
 */
class AndroidLiveRuntimeFactory(
    context: Context,
    private val projectionService: () -> ShareScreenSessionService?,
    private val streamConfig: RtmpStreamSession.Config = RtmpStreamSession.Config(),
    private val sceneProvider: () -> SceneProject? = { null }
) : LiveSessionController.RuntimeFactory {

    private val appContext = context.applicationContext

    override fun create(): LiveSessionController.Runtime {
        return AndroidLiveRuntime(
            appContext = appContext,
            projectionService = projectionService,
            streamConfig = streamConfig,
            sceneProvider = sceneProvider
        )
    }

    private class AndroidLiveRuntime(
        private val appContext: Context,
        private val projectionService: () -> ShareScreenSessionService?,
        private val streamConfig: RtmpStreamSession.Config,
        private val sceneProvider: () -> SceneProject?
    ) : LiveSessionController.Runtime {

        private val mainHandler = Handler(Looper.getMainLooper())
        private val runtimeId = UUID.randomUUID().toString()
        private val audioStopRequested = AtomicBoolean(false)

        private var screenLayer: ShareScreenLayerController? = null
        private val sceneCanvasLayers = mutableListOf<SceneCanvasLayerController>()
        private var screenCheck: Runnable? = null
        private var screenCheckAttempts = 0
        private var released = false
        private var streamListener: LiveSessionController.RtmpListener? = null
        private var streamConnectedReported = false
        private var streamFailureReported = false
        private var rtmpConnected = false
        private var audioReady = false

        private var stream: RtmpStreamSession? = null
        private var multiStream: MultiRtmpStreamSession? = null
        private var singleDestinationProfile: RtmpDestinationProfile? = null
        private var audioMixerSession: OssAudioMixerSession? = null
        private var activeProject: SceneProject? = null
        private var activeStreamConfig: RtmpStreamSession.Config = streamConfig
        private var sceneProjectSubscription: AutoCloseable? = null
        private var dualPortraitStream: RtmpStreamSession? = null
        private var dualLandscapeStream: RtmpStreamSession? = null
        private var dualPortraitProfile: RtmpDestinationProfile? = null
        private var dualLandscapeProfile: RtmpDestinationProfile? = null
        private var dualPortraitProject: SceneProject? = null
        private var dualLandscapeProject: SceneProject? = null
        private var dualPortraitSceneLayer: SceneCanvasLayerController? = null
        private var dualLandscapeSceneLayer: SceneCanvasLayerController? = null
        private var dualPortraitFailed = false
        private var dualLandscapeFailed = false
        private var dualExpectedOutputs = 0

        override fun prepare(): Boolean {
            checkMainThread()
            val project = sceneProvider()
            if (project == null) {
                log(OssLogLevel.ERROR, "scene_project_unavailable", "No active scene project was supplied to the LIVE runtime", "SCENE_PROJECT_UNAVAILABLE")
                return false
            }
            if (project.layoutMode == SceneLayoutMode.DUAL) return prepareDual(project)
            val scene = project.scenes.firstOrNull { it.id == project.activeSceneId } ?: project.scenes.firstOrNull()
            if (scene == null) {
                log(OssLogLevel.ERROR, "scene_unavailable", "Active project has no scene to stream", "SCENE_UNAVAILABLE")
                return false
            }
            activeProject = project
            sceneProjectSubscription = ActiveSceneProjectRegistry.subscribe { updated ->
                dispatchMain { onActiveSceneProjectUpdated(updated) }
            }
            val outputSize = sceneOutputResolution(scene.canvas)
            activeStreamConfig = streamConfig.copy(
                width = outputSize.width,
                height = outputSize.height
            )

            val bufferAudioSource = BufferAudioSource()
            val enabledProfiles = try {
                RtmpDestinationProfileStore.load(appContext).filter { it.enabled }
            } catch (error: Exception) {
                log(
                    OssLogLevel.ERROR,
                    "destination_vault_load_failed",
                    "Unable to decrypt RTMP destination profiles",
                    "RTMP_DESTINATION_VAULT_FAILED",
                    error
                )
                return false
            }

            if (enabledProfiles.size > 1) {
                val newMultiStream = MultiRtmpStreamSession(
                    context = appContext,
                    profiles = enabledProfiles,
                    audioSource = bufferAudioSource,
                    listener = object : MultiRtmpStreamSession.Listener {
                        override fun onStateChanged(
                            state: MultiRtmpStreamSession.State,
                            destinations: List<MultiRtmpStreamSession.DestinationSnapshot>
                        ) {
                            dispatchMain {
                                if (released || audioStopRequested.get()) return@dispatchMain
                                when (state) {
                                    MultiRtmpStreamSession.State.LIVE -> {
                                        rtmpConnected = true
                                        reportConnectedIfReady()
                                    }
                                    MultiRtmpStreamSession.State.FAILED -> {
                                        if (destinations.none { it.state == MultiRtmpStreamSession.DestinationState.CONNECTED }) {
                                            val failures = destinations
                                                .filter { it.state == MultiRtmpStreamSession.DestinationState.FAILED || it.state == MultiRtmpStreamSession.DestinationState.AUTH_ERROR }
                                                .mapNotNull { destination -> destination.detail?.let { destination.name + ": " + it } }
                                            reportFailureOnce(failures.joinToString("; ").ifBlank { "All RTMP destinations failed; no encoder detail was returned" })
                                        }
                                    }
                                    MultiRtmpStreamSession.State.STOPPED -> {
                                        if (rtmpConnected) reportFailureOnce()
                                    }
                                    else -> Unit
                                }
                            }
                        }

                        override fun onDestinationChanged(
                            destination: MultiRtmpStreamSession.DestinationSnapshot
                        ) {
                            log(
                                if (destination.state == MultiRtmpStreamSession.DestinationState.CONNECTED) OssLogLevel.INFO else OssLogLevel.WARN,
                                "rtmp_destination_state",
                                "RTMP destination state: ${destination.state}",
                                destinationId = destination.id
                            )
                        }
                    }
                )
                if (!newMultiStream.prepare(
                        MultiRtmpStreamSession.Config(
                            width = activeStreamConfig.width,
                            height = activeStreamConfig.height,
                            fps = activeStreamConfig.fps,
                            videoBitrate = activeStreamConfig.videoBitrate,
                            audioSampleRate = activeStreamConfig.audioSampleRate,
                            audioStereo = activeStreamConfig.audioStereo,
                            audioBitrate = activeStreamConfig.audioBitrate
                        )
                    )
                ) {
                    runCatching { newMultiStream.release() }
                    log(
                        OssLogLevel.ERROR,
                        "multi_encoder_prepare_failed",
                        "RootEncoder could not prepare shared multi-destination codecs",
                        "LIVE_MULTI_ENCODER_PREPARE_FAILED"
                    )
                    return false
                }
                multiStream = newMultiStream
            } else {
                singleDestinationProfile = enabledProfiles.singleOrNull()
                val newStream = RtmpStreamSession(
                    context = appContext,
                    listener = RtmpStreamSession.Listener { state, detail ->
                        dispatchMain { onRtmpStateChanged(state, detail) }
                    },
                    audioSource = bufferAudioSource
                )
                if (!newStream.prepare(activeStreamConfig)) {
                    runCatching { newStream.release() }
                    log(
                        OssLogLevel.ERROR,
                        "encoder_prepare_failed",
                        "RootEncoder could not prepare video/audio codecs",
                        "LIVE_ENCODER_PREPARE_FAILED"
                    )
                    return false
                }
                stream = newStream
            }
            val mixerSettings = AudioMixerSettingsStore.load(appContext)
            audioMixerSession = OssAudioMixerSession(
                context = appContext,
                bufferAudioSource = bufferAudioSource,
                initialChannelConfigs = arrayOf(mixerSettings.microphone, mixerSettings.internalAudio),
                initialLiveMasterGain = mixerSettings.liveMasterGain,
                initialMonitorMasterGain = mixerSettings.monitorMasterGain,
                onCaptureStatus = { snapshot ->
                log(
                    if (snapshot.hasAnySource) OssLogLevel.INFO else OssLogLevel.WARN,
                    "audio_capture_status",
                    "Audio sources: mic=${snapshot.microphone.state}, internal=${snapshot.internalAudio.state}",
                    snapshot.microphone.errorCode ?: snapshot.internalAudio.errorCode
                )
                },
                onFatalError = { error ->
                    log(
                        OssLogLevel.ERROR,
                        "audio_mixer_worker_failed",
                        "Audio mixer worker failed while LIVE; initiating session failure cleanup",
                        "AUDIO_MIXER_WORKER_FAILED",
                        error
                    )
                    dispatchMain { reportFailureOnce() }
                }
            )
            AudioMixerControlBus.attach(checkNotNull(audioMixerSession))
            log(
                OssLogLevel.INFO,
                "runtime_prepared",
                "RootEncoder prepared with OSS BufferAudioSource; independent mixer is ready to start"
            )
            return true
        }



        /**
         * First DUAL prototype: two independent RTMP encoders and GL scene
         * compositors with one shared audio mixer. Share Screen is rejected
         * until the shared GPU capture fan-out is integrated.
         */
        private fun prepareDual(project: SceneProject): Boolean {
            val plan = runCatching { DualOrientationOutputPlan.create(project) }.getOrElse { error ->
                log(OssLogLevel.ERROR, "dual_layout_invalid", error.message ?: "DUAL layouts are incomplete", "DUAL_LAYOUT_INVALID", error)
                return false
            }
            val portraitScene = plan.portraitProject.scenes.firstOrNull { it.id == plan.portraitProject.activeSceneId }
                ?: plan.portraitProject.scenes.firstOrNull()
            val landscapeScene = plan.landscapeProject.scenes.firstOrNull { it.id == plan.landscapeProject.activeSceneId }
                ?: plan.landscapeProject.scenes.firstOrNull()
            if (portraitScene == null || landscapeScene == null) return false

            fun hasShareScreen(snapshot: SceneProject): Boolean {
                val sources = snapshot.sources.associateBy { it.id }
                return snapshot.scenes.any { scene ->
                    scene.elements.any { element ->
                        element.visible && sources[element.sourceId]?.let {
                            it.enabled && it.type == SceneSourceType.SHARE_SCREEN
                        } == true
                    }
                }
            }
            if (hasShareScreen(plan.portraitProject) || hasShareScreen(plan.landscapeProject)) {
                log(OssLogLevel.ERROR, "dual_share_screen_not_supported",
                    "DUAL prototype currently supports scene compositing without Share Screen; shared GPU capture is pending",
                    "DUAL_SHARE_SCREEN_NOT_INTEGRATED")
                return false
            }

            val routes = try {
                DualRtmpDestinationPlan.resolveAssigned(RtmpDestinationProfileStore.load(appContext))
            } catch (error: Exception) {
                log(OssLogLevel.ERROR, "dual_rtmp_routes_invalid", error.message ?: "Assign Portrait and Landscape RTMP destinations",
                    "DUAL_RTMP_ROUTES_INVALID", error)
                return false
            }
            activeProject = project
            dualPortraitProject = plan.portraitProject
            dualLandscapeProject = plan.landscapeProject
            dualPortraitProfile = routes.portrait
            dualLandscapeProfile = routes.landscape
            sceneProjectSubscription = ActiveSceneProjectRegistry.subscribe { updated ->
                dispatchMain { onActiveSceneProjectUpdated(updated) }
            }

            val portraitSize = sceneOutputResolution(portraitScene.canvas)
            val landscapeSize = sceneOutputResolution(landscapeScene.canvas)
            val capability = runCatching {
                AndroidDualEncoderCapabilityProbe.probe(
                    AndroidDualEncoderCapabilityProbe.Request(
                        portraitWidth = portraitSize.width,
                        portraitHeight = portraitSize.height,
                        landscapeWidth = landscapeSize.width,
                        landscapeHeight = landscapeSize.height,
                        fps = streamConfig.fps
                    )
                )
            }.getOrElse { error ->
                log(OssLogLevel.ERROR, "dual_encoder_probe_failed",
                    error.message ?: "Unable to inspect AVC encoder capabilities",
                    "DUAL_ENCODER_CAPABILITY_PROBE_FAILED", error)
                return false
            }
            if (!capability.capabilityPairFound) {
                log(OssLogLevel.ERROR, "dual_encoder_pair_unsupported",
                    "No compatible pair of hardware AVC encoders supports both orientation output sizes at the requested frame rate",
                    "DUAL_ENCODER_PAIR_UNSUPPORTED")
                return false
            }
            log(OssLogLevel.INFO, "dual_encoder_pair_available",
                "Hardware AVC capability pair found for both orientation sizes at ${streamConfig.fps} fps; sustained performance is not guaranteed")
            val portraitAudio = BufferAudioSource()
            val landscapeAudio = BufferAudioSource()
            val portrait = RtmpStreamSession(
                context = appContext,
                listener = RtmpStreamSession.Listener { state, detail ->
                    dispatchMain { onDualRtmpStateChanged(true, state, detail) }
                },
                audioSource = portraitAudio
            )
            val landscape = RtmpStreamSession(
                context = appContext,
                listener = RtmpStreamSession.Listener { state, detail ->
                    dispatchMain { onDualRtmpStateChanged(false, state, detail) }
                },
                audioSource = landscapeAudio
            )
            val portraitReady = portrait.prepare(streamConfig.copy(width = portraitSize.width, height = portraitSize.height))
            if (portraitReady) dualPortraitStream = portrait else runCatching { portrait.release() }
            val landscapeReady = landscape.prepare(streamConfig.copy(width = landscapeSize.width, height = landscapeSize.height))
            if (landscapeReady) dualLandscapeStream = landscape else runCatching { landscape.release() }
            dualPortraitFailed = !portraitReady
            dualLandscapeFailed = !landscapeReady
            dualExpectedOutputs = listOf(portraitReady, landscapeReady).count { it }
            if (dualExpectedOutputs == 0) {
                log(OssLogLevel.ERROR, "dual_encoder_prepare_failed", "Neither orientation encoder could be prepared",
                    "DUAL_ENCODER_PREPARE_FAILED")
                return false
            }

            val settings = AudioMixerSettingsStore.load(appContext)
            val audioSources = buildList {
                if (portraitReady) add(portraitAudio)
                if (landscapeReady) add(landscapeAudio)
            }
            audioMixerSession = OssAudioMixerSession(
                context = appContext,
                bufferAudioSource = audioSources.first(),
                additionalBufferAudioSources = audioSources.drop(1),
                initialChannelConfigs = arrayOf(settings.microphone, settings.internalAudio),
                initialLiveMasterGain = settings.liveMasterGain,
                initialMonitorMasterGain = settings.monitorMasterGain,
                onCaptureStatus = { snapshot ->
                    log(if (snapshot.hasAnySource) OssLogLevel.INFO else OssLogLevel.WARN,
                        "audio_capture_status",
                        "DUAL audio: mic=${snapshot.microphone.state}, internal=${snapshot.internalAudio.state}",
                        snapshot.microphone.errorCode ?: snapshot.internalAudio.errorCode)
                },
                onFatalError = { error ->
                    log(OssLogLevel.ERROR, "dual_audio_mixer_failed", "Shared audio mixer failed",
                        "AUDIO_MIXER_WORKER_FAILED", error)
                    dispatchMain { reportFailureOnce() }
                }
            )
            AudioMixerControlBus.attach(checkNotNull(audioMixerSession))
            log(OssLogLevel.INFO, "dual_runtime_prepared",
                "Independent Portrait and Landscape encoders prepared with shared mixer audio fan-out")
            return true
        }

        private fun onDualRtmpStateChanged(
            portrait: Boolean,
            state: RtmpStreamSession.State,
            detail: String?
        ) {
            if (released || audioStopRequested.get()) return
            when (state) {
                RtmpStreamSession.State.LIVE -> {
                    rtmpConnected = true
                    reportConnectedIfReady()
                }
                RtmpStreamSession.State.FAILED, RtmpStreamSession.State.STOPPED -> {
                    if (portrait) dualPortraitFailed = true else dualLandscapeFailed = true
                    val failed = listOf(
                        dualPortraitStream != null && dualPortraitFailed,
                        dualLandscapeStream != null && dualLandscapeFailed
                    ).count { it }
                    if (dualExpectedOutputs > 0 && failed >= dualExpectedOutputs) reportFailureOnce()
                    else log(OssLogLevel.WARN,
                        if (portrait) "dual_portrait_output_failed" else "dual_landscape_output_failed",
                        detail ?: "One orientation failed; the sibling output remains active",
                        "DUAL_OUTPUT_PARTIAL_FAILURE")
                }
                else -> Unit
            }
        }

        private fun attachDualSceneLayers(listener: LiveSessionController.ScreenListener) {
            val targets = listOfNotNull(
                dualPortraitProject?.takeIf { !dualPortraitFailed }?.let { project ->
                    dualPortraitStream?.let { Triple(project, it, true) }
                },
                dualLandscapeProject?.takeIf { !dualLandscapeFailed }?.let { project ->
                    dualLandscapeStream?.let { Triple(project, it, false) }
                }
            )
            if (targets.isEmpty()) { listener.onFailure(); return }
            var pending = targets.size
            var readyCount = 0
            var notified = false
            fun finishOne(success: Boolean) {
                if (notified) return
                if (success) readyCount++
                pending--
                if (pending == 0) {
                    notified = true
                    if (readyCount > 0) listener.onReady() else listener.onFailure()
                }
            }
            targets.forEach { target ->
                val snapshot = target.first
                val streamSession = target.second
                val isPortrait = target.third
                val scene = snapshot.scenes.firstOrNull { it.id == snapshot.activeSceneId }
                    ?: snapshot.scenes.firstOrNull()
                if (scene == null) {
                    finishOne(false)
                    return@forEach
                }
                val layer = runCatching {
                    SceneCanvasLayerController(
                        context = appContext,
                        sourceId = "dual-scene-${if (isPortrait) "portrait" else "landscape"}-$runtimeId",
                        glInterface = streamSession.glInterface()
                    )
                }.getOrElse { error ->
                    log(OssLogLevel.ERROR, "dual_scene_layer_create_failed",
                        error.message ?: "Unable to create orientation compositor",
                        "DUAL_SCENE_LAYER_CREATE_FAILED", error)
                    finishOne(false)
                    return@forEach
                }
                if (isPortrait) dualPortraitSceneLayer = layer else dualLandscapeSceneLayer = layer
                sceneCanvasLayers.add(layer)
                val size = sceneOutputResolution(scene.canvas)
                layer.attach(
                    project = snapshot,
                    scene = scene,
                    outputWidth = size.width,
                    outputHeight = size.height,
                    hasShareScreen = false,
                    onReady = { dispatchMain { finishOne(true) } },
                    onFailure = { dispatchMain { finishOne(false) } }
                )
            }
        }

        private fun onActiveSceneProjectUpdated(updated: SceneProject?) {
            checkMainThread()
            val current = activeProject ?: return
            if (updated == null || updated.id != current.id) {
                log(OssLogLevel.WARN, "live_project_switch_ignored", "Changing projects requires stopping and restarting LIVE")
                return
            }
            if (updated.layoutMode == SceneLayoutMode.DUAL && dualPortraitProject != null && dualLandscapeProject != null) {
                val plan = runCatching { DualOrientationOutputPlan.create(updated) }.getOrNull() ?: return
                fun containsShareScreen(snapshot: SceneProject): Boolean {
                    val sources = snapshot.sources.associateBy { it.id }
                    return snapshot.scenes.any { scene ->
                        scene.elements.any { element ->
                            element.visible && sources[element.sourceId]?.let {
                                it.enabled && it.type == SceneSourceType.SHARE_SCREEN
                            } == true
                        }
                    }
                }
                if (containsShareScreen(plan.portraitProject) || containsShareScreen(plan.landscapeProject)) {
                    log(OssLogLevel.WARN, "dual_scene_update_rejected",
                        "Share Screen is not supported in the current DUAL runtime; the previous live scene remains active",
                        "DUAL_SHARE_SCREEN_NOT_INTEGRATED")
                    return
                }
                val portraitScene = plan.portraitProject.scenes.firstOrNull { it.id == plan.portraitProject.activeSceneId } ?: return
                val landscapeScene = plan.landscapeProject.scenes.firstOrNull { it.id == plan.landscapeProject.activeSceneId } ?: return
                activeProject = updated
                dualPortraitProject = plan.portraitProject
                dualLandscapeProject = plan.landscapeProject
                dualPortraitSceneLayer?.takeIf { it.state == SceneCanvasLayerController.State.READY }?.update(plan.portraitProject, portraitScene)
                dualLandscapeSceneLayer?.takeIf { it.state == SceneCanvasLayerController.State.READY }?.update(plan.landscapeProject, landscapeScene)
                return
            }
            val scene = updated.scenes.firstOrNull { it.id == updated.activeSceneId }
                ?: updated.scenes.firstOrNull()
            if (scene == null) {
                log(OssLogLevel.WARN, "live_scene_update_ignored", "Updated project has no active scene")
                return
            }
            val sources = updated.sources.associateBy { it.id }
            val shareElement = scene.elements.firstOrNull { element ->
                element.visible && sources[element.sourceId]?.let {
                    it.enabled && it.type == SceneSourceType.SHARE_SCREEN
                } == true
            }
            val currentScene = current.scenes.firstOrNull { it.id == current.activeSceneId }
                ?: current.scenes.firstOrNull()
            if (currentScene != null && currentScene.canvas != scene.canvas) {
                log(OssLogLevel.WARN, "live_canvas_resize_ignored", "Changing canvas dimensions requires restarting LIVE")
                return
            }
            val currentSources = current.sources.associateBy { it.id }
            val currentShareElement = currentScene?.elements?.firstOrNull { element ->
                element.visible && currentSources[element.sourceId]?.let {
                    it.enabled && it.type == SceneSourceType.SHARE_SCREEN
                } == true
            }
            val hadShareScreen = currentShareElement != null
            if (hadShareScreen && shareElement != null &&
                currentShareElement?.zIndex != shareElement.zIndex
            ) {
                log(OssLogLevel.WARN, "live_share_layer_order_ignored", "Changing Share Screen z-order requires restarting LIVE")
                return
            }
            if (hadShareScreen != (shareElement != null)) {
                log(OssLogLevel.WARN, "live_share_screen_toggle_ignored", "Adding or removing Share Screen requires restarting LIVE")
                return
            }
            activeProject = updated
            sceneCanvasLayers.forEach { layer ->
                if (layer.state == SceneCanvasLayerController.State.READY) {
                    layer.update(updated, scene)
                } else {
                    log(OssLogLevel.INFO, "live_scene_update_deferred", "Scene update will apply when compositor becomes ready")
                }
            }
            shareElement?.let { element ->
                val transform = element.transform
                screenLayer?.updateTransform(
                    scaleX = transform.width / scene.canvas.width.toFloat() * 100f,
                    scaleY = transform.height / scene.canvas.height.toFloat() * 100f,
                    positionX = transform.x / scene.canvas.width.toFloat() * 100f,
                    positionY = transform.y / scene.canvas.height.toFloat() * 100f,
                    rotationDegrees = transform.rotationDegrees
                )
            }
        }

        override fun startRtmp(
            endpoint: String,
            listener: LiveSessionController.RtmpListener
        ) {
            checkMainThread()
            streamListener = listener
            streamConnectedReported = false
            streamFailureReported = false
            rtmpConnected = false
            audioReady = false
            audioStopRequested.set(false)

            when {
                dualPortraitStream != null || dualLandscapeStream != null -> {
                    dualPortraitStream?.takeIf { !dualPortraitFailed }?.let { output ->
                        runCatching { output.start(dualPortraitProfile?.endpoint() ?: error("Portrait RTMP route missing")) }
                            .onFailure { dualPortraitFailed = true; log(OssLogLevel.ERROR, "dual_portrait_start_failed", it.message ?: "Portrait output failed", "DUAL_PORTRAIT_START_FAILED", it) }
                    }
                    dualLandscapeStream?.takeIf { !dualLandscapeFailed }?.let { output ->
                        runCatching { output.start(dualLandscapeProfile?.endpoint() ?: error("Landscape RTMP route missing")) }
                            .onFailure { dualLandscapeFailed = true; log(OssLogLevel.ERROR, "dual_landscape_start_failed", it.message ?: "Landscape output failed", "DUAL_LANDSCAPE_START_FAILED", it) }
                    }
                    if (dualPortraitFailed && dualLandscapeFailed) { reportFailureOnce(); return }
                }
                multiStream != null -> {
                    if (multiStream?.startAll() == 0) reportFailureOnce()
                }
                else -> checkNotNull(stream) { "RTMP pipeline was not prepared" }
                    .start(singleDestinationProfile?.endpoint() ?: endpoint)
            }

            // RootEncoder starts BufferAudioSource as part of startStream().
            // Start the independent capture/mixer graph afterward so it writes
            // into an initialized, running encoder source.
            if (audioStopRequested.get()) return
            val mixer = checkNotNull(audioMixerSession) { "OSS audio mixer was not prepared" }
            val projection = projectionService()?.getActiveProjection()
            Thread({
                if (audioStopRequested.get()) return@Thread
                val ready = runCatching { mixer.start(projection) }.getOrElse { error ->
                    if (!audioStopRequested.get()) {
                        log(
                            OssLogLevel.ERROR,
                            "audio_graph_start_exception",
                            "OSS audio graph startup threw an exception",
                            "AUDIO_GRAPH_START_EXCEPTION",
                            error
                        )
                    }
                    false
                }
                dispatchMain {
                    if (released || audioStopRequested.get()) return@dispatchMain
                    if (!ready) {
                        reportFailureOnce()
                    } else {
                        audioReady = true
                        reportConnectedIfReady()
                    }
                }
            }, "oss-audio-graph-start").apply {
                isDaemon = true
                start()
            }
        }

        private fun onRtmpStateChanged(state: RtmpStreamSession.State, detail: String?) {
            if (released || audioStopRequested.get()) return
            when (state) {
                RtmpStreamSession.State.LIVE -> {
                    rtmpConnected = true
                    reportConnectedIfReady()
                }
                RtmpStreamSession.State.FAILED -> reportFailureOnce(detail)
                RtmpStreamSession.State.STOPPED -> if (rtmpConnected) reportFailureOnce("RTMP stream disconnected unexpectedly")
                else -> Unit
            }
        }

        private fun reportConnectedIfReady() {
            if (rtmpConnected && audioReady && !streamConnectedReported && !streamFailureReported) {
                streamConnectedReported = true
                log(
                    OssLogLevel.INFO,
                    "live_prerequisites_ready",
                    "RTMP destination and OSS audio mixer are both ready"
                )
                streamListener?.onConnected()
            }
        }

        private fun reportFailureOnce(detail: String? = null) {
            if (streamFailureReported || audioStopRequested.get()) return
            streamFailureReported = true
            log(
                OssLogLevel.ERROR,
                "live_prerequisite_failed",
                detail?.takeIf { it.isNotBlank() } ?: "RTMP connection or OSS audio mixer failed to become ready",
                "LIVE_PREREQUISITE_FAILED"
            )
            streamListener?.onFailure(detail)
        }

        override fun attachScreen(listener: LiveSessionController.ScreenListener) {
            checkMainThread()
            if (dualPortraitStream != null || dualLandscapeStream != null) {
                attachDualSceneLayers(listener)
                return
            }
            val project = activeProject
            if (project == null) {
                log(OssLogLevel.ERROR, "scene_project_unavailable", "Cannot start LIVE without an active scene project", "SCENE_PROJECT_UNAVAILABLE")
                listener.onFailure()
                return
            }
            val scene = project.scenes.firstOrNull { it.id == project.activeSceneId }
                ?: project.scenes.firstOrNull()
            if (scene == null) {
                log(OssLogLevel.ERROR, "scene_unavailable", "Active project has no scene", "SCENE_UNAVAILABLE")
                listener.onFailure()
                return
            }
            val sources = project.sources.associateBy { it.id }
            val shareElement = scene.elements.firstOrNull { element ->
                element.visible && sources[element.sourceId]?.let {
                    it.enabled && it.type == SceneSourceType.SHARE_SCREEN
                } == true
            }
            val glInterface = multiStream?.glInterface()
                ?: stream?.glInterface()
                ?: run { listener.onFailure(); return }

            if (shareElement == null) {
                val layer = SceneCanvasLayerController(
                    context = appContext,
                    sourceId = "scene-layer-all-$runtimeId",
                    glInterface = glInterface
                )
                sceneCanvasLayers.add(layer)
                layer.attach(
                    project = project,
                    scene = scene,
                    outputWidth = activeStreamConfig.width,
                    outputHeight = activeStreamConfig.height,
                    hasShareScreen = false,
                    onReady = {
                        val latest = activeProject
                        val latestScene = latest?.scenes?.firstOrNull { it.id == latest.activeSceneId }
                            ?: latest?.scenes?.firstOrNull()
                        if (latest != null && latest.id == project.id && latestScene != null && latest !== project) {
                            layer.update(latest, latestScene)
                        }
                        listener.onReady()
                    },
                    onFailure = { listener.onFailure() }
                )
                return
            }

            val belowLayer = SceneCanvasLayerController(
                context = appContext,
                sourceId = "scene-layer-below-$runtimeId",
                glInterface = glInterface,
                layerPosition = SceneCanvasLayerController.LayerPosition.BELOW_SHARE_SCREEN,
                shareScreenZIndex = shareElement.zIndex
            )
            sceneCanvasLayers.add(belowLayer)
            belowLayer.attach(
                project = project,
                scene = scene,
                outputWidth = activeStreamConfig.width,
                outputHeight = activeStreamConfig.height,
                hasShareScreen = true,
                onReady = {
                    val latestProject = activeProject ?: project
                    val latestScene = latestProject.scenes.firstOrNull { it.id == latestProject.activeSceneId }
                        ?: latestProject.scenes.firstOrNull()
                    if (latestScene == null) {
                        listener.onFailure()
                    } else {
                        if (latestProject !== project) belowLayer.update(latestProject, latestScene)
                        attachShareScreenAndAboveLayer(
                            latestProject,
                            latestScene,
                            shareElement.zIndex,
                            glInterface,
                            listener
                        )
                    }
                },
                onFailure = { listener.onFailure() }
            )
        }

        private fun attachShareScreenAndAboveLayer(
            project: SceneProject,
            scene: com.iamahsana.ossstudio.scene.model.Scene,
            shareScreenZIndex: Int,
            glInterface: com.pedro.library.view.GlStreamInterface,
            listener: LiveSessionController.ScreenListener
        ) {
            checkMainThread()
            val sources = project.sources.associateBy { it.id }
            val shareElement = scene.elements.firstOrNull { element ->
                element.visible && element.zIndex == shareScreenZIndex &&
                    sources[element.sourceId]?.let { it.enabled && it.type == SceneSourceType.SHARE_SCREEN } == true
            } ?: run { listener.onFailure(); return }
            val projection = projectionService()?.getActiveProjection()
            if (projection == null) {
                log(
                    OssLogLevel.ERROR,
                    "projection_unavailable",
                    "The active scene contains Share Screen but no MediaProjection is available",
                    "SCREEN_PROJECTION_UNAVAILABLE"
                )
                listener.onFailure()
                return
            }

            val transform = shareElement.transform
            val layer = ShareScreenLayerController(
                sourceId = shareElement.sourceId,
                glInterface = glInterface
            )
            screenLayer = layer
            screenCheckAttempts = 0
            try {
                layer.attach(
                    mediaProjection = projection,
                    width = activeStreamConfig.width,
                    height = activeStreamConfig.height,
                    densityDpi = appContext.resources.displayMetrics.densityDpi,
                    scaleX = transform.width / scene.canvas.width.toFloat() * 100f,
                    scaleY = transform.height / scene.canvas.height.toFloat() * 100f,
                    positionX = transform.x / scene.canvas.width.toFloat() * 100f,
                    positionY = transform.y / scene.canvas.height.toFloat() * 100f,
                    rotationDegrees = transform.rotationDegrees
                )
                watchScreenReadiness(layer, listener) {
                    val latestProject = activeProject ?: project
                    val latestScene = latestProject.scenes.firstOrNull { it.id == latestProject.activeSceneId }
                        ?: latestProject.scenes.firstOrNull()
                    if (latestScene == null) {
                        listener.onFailure()
                        return@watchScreenReadiness
                    }
                    val aboveLayer = SceneCanvasLayerController(
                        context = appContext,
                        sourceId = "scene-layer-above-$runtimeId",
                        glInterface = glInterface,
                        layerPosition = SceneCanvasLayerController.LayerPosition.ABOVE_SHARE_SCREEN,
                        shareScreenZIndex = shareScreenZIndex
                    )
                    sceneCanvasLayers.add(aboveLayer)
                    aboveLayer.attach(
                        project = latestProject,
                        scene = latestScene,
                        outputWidth = activeStreamConfig.width,
                        outputHeight = activeStreamConfig.height,
                        hasShareScreen = true,
                        onReady = {
                            val newest = activeProject
                            val newestScene = newest?.scenes?.firstOrNull { it.id == newest.activeSceneId }
                                ?: newest?.scenes?.firstOrNull()
                            if (newest != null && newest.id == project.id && newestScene != null && newest !== latestProject) {
                                aboveLayer.update(newest, newestScene)
                            }
                            listener.onReady()
                        },
                        onFailure = { listener.onFailure() }
                    )
                }
            } catch (error: Exception) {
                log(
                    OssLogLevel.ERROR,
                    "screen_attach_exception",
                    error.message ?: "Share Screen attach failed",
                    "SCREEN_SOURCE_ATTACH_FAILED",
                    error
                )
                listener.onFailure()
            }
        }

        private fun watchScreenReadiness(
            layer: ShareScreenLayerController,
            listener: LiveSessionController.ScreenListener,
            onReady: () -> Unit = { listener.onReady() }
        ) {
            val check = object : Runnable {
                override fun run() {
                    if (released || screenLayer !== layer) return
                    when (layer.state) {
                        ShareScreenLayerController.State.CAPTURING -> {
                            screenCheck = null
                            log(
                                OssLogLevel.INFO,
                                "screen_source_ready",
                                "Share Screen VirtualDisplay is attached to RootEncoder GL"
                            )
                            onReady()
                        }
                        ShareScreenLayerController.State.FAILED,
                        ShareScreenLayerController.State.STOPPED -> {
                            screenCheck = null
                            listener.onFailure()
                        }
                        else -> {
                            screenCheckAttempts++
                            if (screenCheckAttempts >= MAX_SCREEN_CHECKS) {
                                screenCheck = null
                                log(
                                    OssLogLevel.ERROR,
                                    "screen_attach_timeout",
                                    "Share Screen did not become ready before adapter timeout",
                                    "SCREEN_SOURCE_READY_TIMEOUT"
                                )
                                listener.onFailure()
                            } else {
                                mainHandler.postDelayed(this, SCREEN_CHECK_INTERVAL_MS)
                            }
                        }
                    }
                }
            }
            screenCheck = check
            mainHandler.post(check)
        }

        override fun detachScreen() {
            checkMainThread()
            screenCheck?.let(mainHandler::removeCallbacks)
            screenCheck = null
            sceneCanvasLayers.toList().asReversed().forEach { layer -> runCatching { layer.detach() } }
            sceneCanvasLayers.clear()
            dualPortraitSceneLayer = null
            dualLandscapeSceneLayer = null
            screenLayer?.let {
                it.detach()
                screenLayer = null
            }
        }

        override fun stopRtmp() {
            checkMainThread()
            if (dualPortraitStream != null || dualLandscapeStream != null) {
                runCatching { dualPortraitStream?.stop() }
                runCatching { dualLandscapeStream?.stop() }
            } else {
                multiStream?.stopAndRelease() ?: stream?.stop()
            }
        }

        override fun stopAudio(completion: (AudioStopStatus) -> Unit) {
            checkMainThread()
            audioStopRequested.set(true)
            val mixer = audioMixerSession ?: run {
                completion(AudioStopStatus(true, true, true))
                return
            }
            mixer.stopAsync { result ->
                dispatchMain {
                    if (!result.completed) {
                        log(
                            OssLogLevel.ERROR,
                            "audio_cleanup_incomplete",
                            "Audio cleanup status: mixer=${result.mixerStopped}, capture=${result.captureStopped}, monitor=${result.monitorStopped}",
                            "AUDIO_GRAPH_CLEANUP_PENDING"
                        )
                    }
                    if (result.completed) AudioMixerControlBus.detach(mixer)
                    completion(
                        AudioStopStatus(
                            mixerStopped = result.mixerStopped,
                            captureStopped = result.captureStopped,
                            monitorStopped = result.monitorStopped
                        )
                    )
                }
            }
        }

        override fun stopProjection(): Boolean {
            checkMainThread()
            val service = projectionService() ?: return true
            return if (service.getActiveProjection() == null) {
                true
            } else {
                service.stopProjectionSession()
            }
        }

        override fun releaseRtmp() {
            checkMainThread()
            released = true
            screenCheck?.let(mainHandler::removeCallbacks)
            screenCheck = null
            runCatching { dualPortraitStream?.release() }
            runCatching { dualLandscapeStream?.release() }
            dualPortraitStream = null
            dualLandscapeStream = null
            dualPortraitProfile = null
            dualLandscapeProfile = null
            dualPortraitProject = null
            dualLandscapeProject = null
            multiStream?.release()
            multiStream = null
            stream?.release()
            stream = null
            singleDestinationProfile = null
            sceneProjectSubscription?.close()
            sceneProjectSubscription = null
            activeProject = null
            if (audioMixerSession?.state == OssAudioMixerSession.State.STOPPED) {
                audioMixerSession?.let(AudioMixerControlBus::detach)
                audioMixerSession = null
            }
        }

        private fun dispatchMain(action: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) action()
            else mainHandler.post(action)
        }

        private fun checkMainThread() {
            check(Looper.myLooper() == Looper.getMainLooper()) {
                "AndroidLiveRuntime lifecycle must run on the main thread"
            }
        }

        private fun log(
            level: OssLogLevel,
            event: String,
            message: String,
            errorCode: String? = null,
            error: Throwable? = null,
            destinationId: String? = null
        ) {
            OssLogger.log(
                level = level,
                subsystem = "OSS/Stream/Core",
                component = "AndroidLiveRuntime",
                event = event,
                message = message,
                errorCode = errorCode,
                context = OssLogContext(operationId = runtimeId, destinationId = destinationId),
                throwable = error
            )
        }

        companion object {
            private const val SCREEN_CHECK_INTERVAL_MS = 50L
            private const val MAX_SCREEN_CHECKS = 120
        }
    }
}
