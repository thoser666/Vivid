package com.vivid.feature.streaming

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.pedro.common.ConnectChecker
import com.pedro.library.multiple.MultiCamera2
import com.pedro.library.multiple.MultiDisplay
import com.pedro.library.multiple.MultiFromFile
import com.pedro.library.view.GlStreamInterface
import com.vivid.feature.streaming.compositor.capture.SceneUsbLocator
import com.vivid.feature.streaming.source.DisplayFactory
import com.vivid.feature.streaming.source.PlayerFactory
import com.vivid.feature.streaming.source.VideoSourceKind
import com.vivid.feature.streaming.source.VideoSourceRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * #473: UVC ist eine optionale Quelle. Ohne angeschlossene USB-Kamera ist der
 * Locator leer — ein Wechsel auf UVC muss dann abgelehnt werden, statt eine
 * Quelle ohne Ziel zu oeffnen (Camera2 liefert sonst eine leere/fehlende
 * Kamera und der Fehler faellt erst im Encoder auf).
 *
 * Die UI blendet den Eintrag ohne Geraet aus; dieser Test haelt die zweite
 * Verteidigungslinie in der Engine fest (direkte Aufrufe, Wiederherstellung
 * einer Szene nach dem Abziehen des Geraets).
 */
class StreamingEngineUvcGateTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var context: Context
    private lateinit var camera: MultiCamera2
    private lateinit var streamingEngine: StreamingEngine

    @BeforeEach
    fun setUp() {
        context = mockk(relaxed = true)
        every { context.getSystemService(Context.WINDOW_SERVICE) } returns
            mockk<android.view.WindowManager>(relaxed = true)
        every { context.filesDir } returns tempDir
        camera = mockk(relaxed = true)
        every { camera.glInterface } returns mockk<GlStreamInterface>(relaxed = true)

        streamingEngine = StreamingEngine(
            context,
            object : CameraFactory {
                override fun create(connectCheckers: List<ConnectChecker>): MultiCamera2 = camera
            },
            object : DisplayFactory {
                override fun create(connectCheckers: List<ConnectChecker>): MultiDisplay =
                    mockk(relaxed = true)
            },
            object : PlayerFactory {
                override fun create(connectCheckers: List<ConnectChecker>): MultiFromFile =
                    mockk(relaxed = true)
            },
            VideoSourceRegistry(),
        )
        streamingEngine.displayRotationDegrees = { 0 }
        streamingEngine.launchCameraOpen = { it() }
        streamingEngine.runOnMain = { it() }
    }

    @Test
    fun `a uvc switch without a device is refused and keeps the camera source`() {
        assertFalse(
            streamingEngine.switchSource(VideoSourceKind.UVC),
            "ohne USB-Videogeraet darf der Quellenwechsel nicht durchlaufen",
        )
        assertEquals(VideoSourceKind.CAMERA, streamingEngine.activeSourceKind.value)
        verify(exactly = 0) { camera.startStream(any(), any(), any()) }
    }

    @Test
    fun `an explicit USB selection uses the requested device and requires permission`() {
        val first = usbCamera("/dev/bus/usb/001/001", "first")
        val second = usbCamera("/dev/bus/usb/001/002", "second")
        val manager = mockk<UsbManager> {
            every { deviceList } returns hashMapOf(first.deviceName to first, second.deviceName to second)
            every { hasPermission(first) } returns true
            every { hasPermission(second) } returnsMany listOf(false, true, true, true)
        }
        every { context.getSystemService(Context.USB_SERVICE) } returns manager
        streamingEngine.useSceneBackedIdlePreview = true

        assertFalse(streamingEngine.selectUvcDevice(second.deviceName))
        assertEquals(VideoSourceKind.CAMERA, streamingEngine.activeSourceKind.value)
        assertTrue(streamingEngine.selectUvcDevice(second.deviceName))

        val graph = requireNotNull(streamingEngine.sceneComposition.value)
        val source = graph.sources.single { it.id == graph.layers.single { it.followsPrimaryInput }.sourceId }
        val identity = SceneUsbLocator.parse(source.locator)
        assertEquals(VideoSourceKind.UVC, streamingEngine.activeSourceKind.value)
        assertEquals(second.deviceName, identity?.deviceNameHint)
        assertEquals("second", identity?.serialNumber)
    }

    private fun usbCamera(path: String, serial: String): UsbDevice = mockk {
        every { deviceName } returns path
        every { deviceClass } returns UsbConstants.USB_CLASS_VIDEO
        every { vendorId } returns 1
        every { productId } returns 2
        every { serialNumber } returns serial
    }
}
