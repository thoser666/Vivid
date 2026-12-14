package com.vivid.feature.streaming

import com.vivid.core.data.AppSettings
import com.vivid.core.data.CameraMode
import com.vivid.core.data.ReplayAudioMode
import com.vivid.core.data.ResolvedEncoderConfig

fun StreamingEngine.startConfiguredReplay(settings: AppSettings): Boolean {
    configureCameraMode(if (settings.videoFps == 30) CameraMode.STANDARD else settings.cameraMode)
    configureStreamVideo(settings)
    configureEncoder(
        ResolvedEncoderConfig(
            settings.videoCodecPreference,
            settings.encoderPreset,
            false,
            settings.videoFps ?: settings.encoderPreset.fps,
        ),
        settings.encoderAutoFallback,
    )
    return startReplay(includeAudio = settings.replayAudioMode == ReplayAudioMode.ALL)
}
