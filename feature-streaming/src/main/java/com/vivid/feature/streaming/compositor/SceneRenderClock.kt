package com.vivid.feature.streaming.compositor

import com.pedro.library.view.ForceRenderer
import com.pedro.library.view.GlStreamInterface
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps a legacy GL stream drawing when a scene is added after GL has started.
 * RootEncoder starts its own ForceRenderer only in GlStreamInterface.start().
 * Native NoVideoSource sessions use that existing clock instead of this one.
 */
internal class SceneRenderClock(private val renderer: ForceRenderer = ForceRenderer()) {
    @Volatile private var owner: GlStreamInterface? = null

    @Volatile private var generation = 0L

    @Volatile private var retireWhenStopped = true
    private var fps = 0
    private val requestedFrame = AtomicBoolean(false)

    /**
     * Starts or retires the ticker. [retireWhenStopped] is false for the scene
     * output whose GL starts asynchronously: its tick waits for `isRunning`
     * instead of retiring before RootEncoder's executor initializes the pipeline.
     */
    @Synchronized
    fun update(gl: GlStreamInterface?, framesPerSecond: Int = 30, retireWhenStopped: Boolean = true) {
        require(framesPerSecond in 1..120)
        if (owner === gl && (gl == null || (fps == framesPerSecond && this.retireWhenStopped == retireWhenStopped))) return
        this.retireWhenStopped = retireWhenStopped
        owner = null
        val currentGeneration = ++generation
        renderer.stop()
        requestedFrame.set(false)
        if (gl == null) return
        fps = framesPerSecond
        owner = gl
        renderer.setEnabled(true, framesPerSecond)
        renderer.start {
            if (generation == currentGeneration && owner === gl) {
                if (!gl.isRunning) {
                    if (retireWhenStopped) retire(gl, currentGeneration)
                    return@start
                }
                try {
                    requestedFrame.set(true)
                    gl.onFrameAvailable(null)
                } catch (_: RejectedExecutionException) {
                    // GL can shut down between isRunning and executor submission.
                    requestedFrame.set(false)
                }
            }
        }
    }

    @Synchronized
    private fun retire(gl: GlStreamInterface, expectedGeneration: Long) {
        if (owner === gl && generation == expectedGeneration) update(null)
    }

    /** Source-driven draws suppress fallback; our own draws keep the configured cadence. */
    @Synchronized
    fun frameRendered(gl: GlStreamInterface) {
        if (owner === gl && !requestedFrame.getAndSet(false)) renderer.frameAvailable()
    }
}
