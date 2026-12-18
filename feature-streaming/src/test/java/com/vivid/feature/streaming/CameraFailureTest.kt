package com.vivid.feature.streaming

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Grenze zwischen RootEncoder und Vivid (#497/#500/#499/#350/#336/#412).
 *
 * Geprüft wird, dass die RootEncoder-Texte an **einer** Stelle klassifiziert werden:
 * Session-Defekte (`Configuration failed`, `Create capture session failed: …`) sind
 * Fallback-Kandidaten und bleiben Fehler-Events; `Open camera … failed`,
 * `disconnected`, `Camera no detected` und `Camera recover exhausted` sind erwartete
 * Gerätezustände. #497 kommt aus der app-eigenen Bridge und ist kein RootEncoder-Text.
 */
class CameraFailureTest {

    @Test
    fun `session setup defects are classified as fallback candidates`() {
        val configure = classifyRootEncoderCameraError("Configuration failed")
        assertEquals(CameraFailureKind.SESSION_CONFIGURATION_FAILED, configure.kind)
        assertEquals(CameraFailureSource.ROOT_ENCODER, configure.source)
        assertTrue(configure.isSessionSetupFailure)
        assertFalse(configure.isExpectedDeviceState)

        val create = classifyRootEncoderCameraError(
            "Create capture session failed: CAMERA_DISCONNECTED (2): checkPidStatus:2802",
        )
        assertEquals(CameraFailureKind.SESSION_CREATION_FAILED, create.kind)
        assertEquals(CameraFailureSource.ROOT_ENCODER, create.source)
        assertTrue(create.isSessionSetupFailure)
        assertFalse(create.isExpectedDeviceState)
    }

    @Test
    fun `open missing disconnect and recovery messages are expected device states`() {
        val openId = classifyRootEncoderCameraError("Open camera 5 failed")
        assertEquals(CameraFailureKind.CAMERA_OPEN_FAILED, openId.kind)
        assertTrue(openId.isExpectedDeviceState)

        val openAsync = classifyRootEncoderCameraError("Open camera failed: 4")
        assertEquals(CameraFailureKind.CAMERA_OPEN_FAILED, openAsync.kind)
        assertTrue(openAsync.isExpectedDeviceState)

        val disconnected = classifyRootEncoderCameraError("disconnected")
        assertEquals(CameraFailureKind.CAMERA_DISCONNECTED, disconnected.kind)
        assertTrue(disconnected.isExpectedDeviceState)

        val missing = classifyRootEncoderCameraError("pa0/ja0: Camera no detected")
        assertEquals(CameraFailureKind.CAMERA_MISSING, missing.kind)
        assertTrue(missing.isExpectedDeviceState)

        val exhausted = classifyRootEncoderCameraError("Camera recover exhausted (available:0) — stopping stream cleanly")
        assertEquals(CameraFailureKind.CAMERA_RECOVERY_EXHAUSTED, exhausted.kind)
        assertTrue(exhausted.isExpectedDeviceState)
    }

    @Test
    fun `unknown text stays unknown and is not treated as an operating state`() {
        val unknown = classifyRootEncoderCameraError("something new from RootEncoder")
        assertEquals(CameraFailureKind.UNKNOWN, unknown.kind)
        assertEquals(CameraFailureSource.ROOT_ENCODER, unknown.source)
        assertFalse(unknown.isSessionSetupFailure)
        assertFalse(unknown.isExpectedDeviceState)

        assertFalse(classifyRootEncoderCameraError("").isExpectedDeviceState)
        assertFalse(classifyRootEncoderCameraError("").isSessionSetupFailure)
    }

    @Test
    fun `the high speed bridge failure is app owned not RootEncoder`() {
        val failure = classifyExperimentalCaptureFailure(
            IllegalStateException("High-speed camera disconnected"),
        )
        assertEquals(CameraFailureKind.HIGH_SPEED_CAPTURE_FAILED, failure.kind)
        assertEquals(CameraFailureSource.APP_BRIDGE, failure.source)
        assertFalse(failure.isSessionSetupFailure)
        assertFalse(failure.isExpectedDeviceState)
        assertEquals("High-speed camera disconnected", failure.raw)
    }

    @Test
    fun `each camera failure family maps to its clear localized message`() {
        assertEquals(
            R.string.streaming_error_camera_configuration,
            classifyRootEncoderCameraError("Configuration failed").messageRes(),
        )
        assertEquals(
            R.string.streaming_error_camera_configuration,
            classifyRootEncoderCameraError("Create capture session failed: CAMERA_DISCONNECTED").messageRes(),
        )
        assertEquals(
            R.string.streaming_error_camera_busy,
            classifyRootEncoderCameraError("Open camera 5 failed").messageRes(),
        )
        assertEquals(
            R.string.streaming_error_camera_busy,
            classifyRootEncoderCameraError("Camera no detected").messageRes(),
        )
        assertEquals(
            R.string.streaming_error_camera_disconnected,
            classifyRootEncoderCameraError("disconnected").messageRes(),
        )
        assertEquals(
            R.string.streaming_error_camera_failed,
            classifyRootEncoderCameraError("something new from RootEncoder").messageRes(),
        )
    }

    @Test
    fun `expected operating state helper shares the classifier`() {
        assertTrue(isExpectedCameraOperatingState("Open camera 5 failed"))
        assertTrue(isExpectedCameraOperatingState("Camera no detected"))
        assertFalse(isExpectedCameraOperatingState("Configuration failed"))
        assertFalse(isExpectedCameraOperatingState("Create capture session failed: CAMERA_DISCONNECTED (2)"))
    }
}
