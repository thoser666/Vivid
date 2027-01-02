package com.vivid.feature.streaming.compositor

import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import com.vivid.core.data.AudioBusMix
import com.vivid.core.data.AudioBusStrip
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.AudioChainPresetId
import com.vivid.core.data.LimiterSettings
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.MicBypassReason
import com.vivid.feature.streaming.compositor.audio.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SceneAudioRouterSourceTest {
    private class Input : AudioSource() {
        var initOk = true
        var startError: Exception? = null
        var stopError: Throwable? = null
        var releaseError: Throwable? = null
        var starts = 0
        var stops = 0
        var releases = 0
        var receiver: GetMicrophoneData? = null
        var afterStop: (() -> Unit)? = null
        override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean) = initOk
        override fun start(getMicrophoneData: GetMicrophoneData) {
            starts++
            receiver = getMicrophoneData
            startError?.let { throw it }
        }
        override fun stop() {
            stops++
            afterStop?.invoke()
            stopError?.let { throw it }
        }
        override fun isRunning() = starts > stops
        override fun release() {
            releases++
            releaseError?.let { throw it }
        }
        fun emit(value: Byte = 1) = Frame(byteArrayOf(value, 0), 0, 2, 1000).also { receiver?.inputPCMData(it) }
        fun emitPcm(left: Int, right: Int = left) = Frame(
            byteArrayOf(
                (left and 0xFF).toByte(),
                ((left shr 8) and 0xFF).toByte(),
                (right and 0xFF).toByte(),
                ((right shr 8) and 0xFF).toByte(),
            ),
            0,
            4,
            2000,
        ).also { receiver?.inputPCMData(it) }
    }
    private val frames = mutableListOf<Frame>()
    private val receiver = object : GetMicrophoneData { override fun inputPCMData(frame: Frame) { frames.add(frame) } }
    private val fallbacks = mutableListOf<Input>()
    private val router = SceneAudioRouterSource { Input().also(fallbacks::add) }.also {
        assertTrue(it.init(32_000, true, true, false))
    }
    private fun input(key: String, made: MutableList<Input>, configure: (Input, Int) -> Unit = { _, _ -> }) =
        SceneAudioInput(key) {
            Input().also {
                configure(it, made.size)
                made.add(it)
            }
        }

    @Test fun `idle selection opens no input and repeated start does not create another capture`() {
        val made = mutableListOf<Input>()
        val selected = input("file", made)
        router.select(selected)
        assertTrue(made.isEmpty())
        router.start(receiver)
        router.start(receiver)
        assertEquals(1, made.size)
        assertEquals(1, made.single().starts)
        assertEquals(32_000, made.single().sampleRate)
        assertTrue(made.single().isStereo)
        assertTrue(made.single().echoCanceler)
        assertFalse(made.single().noiseSuppressor)
        assertSame(made.single().emit(), frames.single())
        router.release()
        router.release()
        assertEquals(1, made.single().stops)
        assertEquals(1, made.single().releases)
    }

    @Test fun `failed input preparation preserves the current source and its packets`() {
        val old = mutableListOf<Input>()
        val bad = mutableListOf<Input>()
        router.select(input("old", old))
        router.start(receiver)
        assertThrows(IllegalStateException::class.java) { router.select(input("bad", bad) { source, _ -> source.initOk = false }) }
        assertEquals("old", router.requestedKey)
        assertEquals(0, old.single().stops)
        assertSame(old.single().emit(), frames.single())
        assertEquals(1, bad.single().releases)
        assertTrue(fallbacks.isEmpty())
        router.release()
    }

    @Test fun `failed start restores the previous input with a fresh decoder and rejects stale callbacks`() {
        val old = mutableListOf<Input>()
        val bad = mutableListOf<Input>()
        router.select(input("old", old))
        router.start(receiver)
        assertThrows(IllegalArgumentException::class.java) {
            router.select(input("bad", bad) { source, _ -> source.startError = IllegalArgumentException("codec failed") })
        }
        assertEquals(2, old.size)
        assertEquals("old", router.requestedKey)
        old.first().emit()
        bad.single().emit()
        assertTrue(frames.isEmpty())
        assertSame(old.last().emit(), frames.single())
        assertEquals(1, old.first().releases)
        assertEquals(1, bad.single().releases)
        router.release()
    }

    @Test fun `failed rollback uses silence and the same requested key can retry`() {
        val old = mutableListOf<Input>()
        val bad = mutableListOf<Input>()
        val selected = input("file", old) { source, index -> if (index == 1) source.initOk = false }
        router.select(selected)
        router.start(receiver)
        val error = assertThrows(IllegalArgumentException::class.java) {
            router.select(input("bad", bad) { source, _ -> source.startError = IllegalArgumentException("bad file") })
        }
        assertTrue(error.suppressed.isNotEmpty())
        assertTrue(router.isRunning())
        assertEquals("file", router.requestedKey)
        assertEquals(1, fallbacks.size)
        assertSame(fallbacks.single().emit(0), frames.single())
        router.select(selected)
        assertEquals(3, old.size)
        assertEquals(1, fallbacks.single().releases)
        router.release()
    }

    @Test fun `stop and restart retain the desired file but never accept packets from its old lease`() {
        val made = mutableListOf<Input>()
        router.select(input("file", made))
        router.start(receiver)
        router.stop()
        router.start(receiver)
        made.first().emit()
        assertTrue(frames.isEmpty())
        assertSame(made.last().emit(), frames.single())
        router.release()
        made.last().emit()
        assertEquals(1, frames.size)
        assertThrows(IllegalStateException::class.java) { router.start(receiver) }
    }

    @Test fun `stop and release errors still retire the callback and release the input`() {
        val made = mutableListOf<Input>()
        router.select(
            input("file", made) { source, _ ->
                source.stopError = IllegalStateException("stop failed")
                source.releaseError = IllegalArgumentException("release failed")
            },
        )
        router.start(receiver)
        val error = assertThrows(IllegalStateException::class.java) { router.stop() }
        assertEquals("release failed", error.suppressed.single().message)
        assertFalse(router.isRunning())
        made.single().emit()
        assertTrue(frames.isEmpty())
        assertEquals(1, made.single().releases)
        router.release()
    }

    @Test fun `fatal stop errors still release the input and retire its callback`() {
        val made = mutableListOf<Input>()
        router.select(input("file", made) { source, _ -> source.stopError = LinkageError("driver unavailable") })
        router.start(receiver)
        assertThrows(LinkageError::class.java) { router.stop() }
        assertEquals(1, made.single().releases)
        assertFalse(router.isRunning())
        made.single().emit()
        assertTrue(frames.isEmpty())
        router.release()
    }

    @Test fun `decoder stop can wait for its last callback without holding the delivery lock`() {
        val made = mutableListOf<Input>()
        router.select(input("file", made))
        router.start(receiver)
        made.single().afterStop = {
            val callback = Thread { made.single().emit() }.apply {
                isDaemon = true
                start()
            }
            callback.join(1000)
            assertFalse(callback.isAlive, "PCM callback was blocked by decoder shutdown")
        }
        router.stop()
        assertTrue(frames.isEmpty())
        router.release()
    }

    @Test fun `illegal live reinitialization cannot change the next input's encoder profile`() {
        val first = mutableListOf<Input>()
        val second = mutableListOf<Input>()
        router.select(input("first", first))
        router.start(receiver)
        assertThrows(IllegalStateException::class.java) { router.init(48_000, false, false, true) }
        router.select(input("second", second))
        assertEquals(32_000, second.single().sampleRate)
        assertTrue(second.single().isStereo)
        assertTrue(second.single().echoCanceler)
        assertFalse(second.single().noiseSuppressor)
        router.release()
    }

    @Test fun `microphone route applies mute and emits state while file audio bypasses untouched`() {
        var now = 0L
        val made = mutableListOf<Input>()
        val fileMade = mutableListOf<Input>()
        val states = mutableListOf<MicAudioState>()
        val wired = SceneAudioRouterSource(timeSourceMs = { now }).also {
            assertTrue(it.init(32_000, true, true, false))
        }
        wired.setAudioStateListener { state -> states.add(state) }
        wired.configureAudioChain(
            AudioChainDocument(busMix = AudioBusMix(microphone = AudioBusStrip(muted = true))),
        )
        val mic = SceneAudioInput(SceneAudioInputKind.MICROPHONE) { Input().also(made::add) }
        wired.select(mic)
        wired.start(receiver)
        made.single().emitPcm(12_000, -12_000)
        val muted = frames.last()
        assertNotSame(made.single(), muted)
        assertEquals(4, muted.size)
        assertEquals(2000L, muted.timeStamp)
        assertTrue(muted.buffer.copyOfRange(0, 4).all { it.toInt() == 0 })
        val mutedState = states.last()
        assertTrue(mutedState.muted)
        assertEquals(MicBypassReason.CHAIN_DISABLED, mutedState.bypassReason)
        assertEquals(-120f, mutedState.levelDbfs)

        now = 100L
        wired.select(SceneAudioInput("file") { Input().also(fileMade::add) })
        val original = fileMade.single().emitPcm(9_000, 9_000)
        assertSame(original, frames.last())
        assertEquals(9_000, frames.last().buffer[0].toInt() and 0xFF or ((frames.last().buffer[1].toInt() and 0xFF) shl 8))
        val fileState = states.last()
        assertEquals(MicBypassReason.NON_MIC_INPUT, fileState.bypassReason)
        assertEquals(-120f, fileState.levelDbfs)
        wired.release()
    }

    @Test fun `microphone sync offset delays only mic PCM and keeps file audio untouched`() {
        val made = mutableListOf<Input>()
        val fileMade = mutableListOf<Input>()
        val wired = SceneAudioRouterSource().also {
            assertTrue(it.init(32_000, true, true, false))
        }
        wired.configureAudioChain(AudioChainDocument(syncOffsetMs = 1))
        val mic = SceneAudioInput(SceneAudioInputKind.MICROPHONE) { Input().also(made::add) }
        wired.select(mic)
        wired.start(receiver)
        repeat(32) {
            made.single().emitPcm(1_000)
            val out = frames.last()
            assertEquals(0, (out.buffer[0].toInt() and 0xFF) or (out.buffer[1].toInt() shl 8))
        }
        made.single().emitPcm(2_000)
        val delayed = frames.last()
        assertEquals(1_000, (delayed.buffer[0].toInt() and 0xFF) or (delayed.buffer[1].toInt() shl 8))

        wired.select(SceneAudioInput("file") { Input().also(fileMade::add) })
        val original = fileMade.single().emitPcm(9_000, 9_000)
        assertSame(original, frames.last())
        wired.release()
    }

    @Test fun `microphone chain processes only after unmute and resets when the source returns`() {
        var now = 0L
        val made = mutableListOf<Input>()
        val fileMade = mutableListOf<Input>()
        val wired = SceneAudioRouterSource(timeSourceMs = { now }).also {
            assertTrue(it.init(32_000, true, true, false))
        }
        val mic = SceneAudioInput(SceneAudioInputKind.MICROPHONE) { Input().also(made::add) }
        wired.select(mic)
        wired.start(receiver)
        wired.configureAudioChain(
            AudioChainDocument(
                chainEnabled = true,
                presetId = AudioChainPresetId.LOUD_CROWD.key,
                parameters = AudioChainPresetId.LOUD_CROWD.parameters,
            ),
        )
        // LOUD_CROWD disables the gate and limits at -1 dBFS; full-scale input is clamped.
        made.single().emitPcm(32_767, -32_768)
        val processed = frames.last()
        assertNotSame(made.single(), processed)
        val ceiling = kotlin.math.floor(Math.pow(10.0, -1.0 / 20.0) * 32_767).toInt()
        val left = (processed.buffer[0].toInt() and 0xFF) or (processed.buffer[1].toInt() shl 8)
        val right = (processed.buffer[2].toInt() and 0xFF) or (processed.buffer[3].toInt() shl 8)
        assertTrue(kotlin.math.abs(left) <= ceiling && kotlin.math.abs(right) <= ceiling)

        // Switching to file audio bypasses byte-identically, then returning to the mic resets state.
        now = 100L
        wired.select(SceneAudioInput("file") { Input().also(fileMade::add) })
        val original = fileMade.single().emitPcm(12_345, -12_345)
        assertSame(original, frames.last())
        wired.select(mic)
        made.last().emitPcm(1_000, -1_000)
        val afterReturn = frames.last()
        assertNotSame(made.last(), afterReturn)
        assertEquals(1_000, (afterReturn.buffer[0].toInt() and 0xFF) or (afterReturn.buffer[1].toInt() shl 8))
        wired.release()
    }

    private fun leftOf(frame: Frame): Int =
        (frame.buffer[frame.offset].toInt() and 0xFF) or (frame.buffer[frame.offset + 1].toInt() shl 8)

    @Test fun `microphone and scene media mix while both run`() {
        val micMade = mutableListOf<Input>()
        val mediaMade = mutableListOf<Input>()
        val wired = SceneAudioRouterSource().also {
            assertTrue(it.init(32_000, true, true, false))
        }
        wired.configureAudioChain(
            AudioChainDocument(
                busMix = AudioBusMix(
                    microphone = AudioBusStrip(limiter = LimiterSettings(enabled = false)),
                    media = AudioBusStrip(limiter = LimiterSettings(enabled = false)),
                    cues = AudioBusStrip(limiter = LimiterSettings(enabled = false)),
                ),
            ),
        )
        wired.select(SceneAudioInput(SceneAudioInputKind.MICROPHONE) { Input().also(micMade::add) })
        wired.selectMedia(SceneAudioInput(SceneAudioInputKind.MEDIA_FILE) { Input().also(mediaMade::add) })
        wired.start(receiver)
        micMade.single().emitPcm(1_000)
        mediaMade.single().emitPcm(1_000)
        micMade.single().emitPcm(1_000)
        assertEquals(2_000, leftOf(frames.last()))
        wired.release()
    }

    @Test fun `app cue renders on the cues bus without opening a microphone`() {
        val wired = SceneAudioRouterSource().also {
            assertTrue(it.init(32_000, true, true, false))
        }
        wired.select(SceneAudioRouterSource.disabled())
        wired.start(receiver)
        wired.pushCue(ShortArray(1_280) { 2_000 }, 640, 5_000L)
        val out = frames.single()
        assertEquals(2_560, out.size)
        assertEquals(2_000, leftOf(out))
        assertEquals(5_000L, out.timeStamp)
        wired.release()
    }
}
