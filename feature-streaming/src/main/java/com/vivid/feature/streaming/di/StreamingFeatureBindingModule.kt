package com.vivid.feature.streaming.di

import com.vivid.core.remote.StreamControl
import com.vivid.feature.streaming.CameraFactory
import com.vivid.feature.streaming.GalleryClipPublisher
import com.vivid.feature.streaming.HighlightClipService
import com.vivid.feature.streaming.HighlightStore
import com.vivid.feature.streaming.MediaMetadataDurationReader
import com.vivid.feature.streaming.MediaMetadataReplayThumbnailStore
import com.vivid.feature.streaming.MediaMuxerClipExporter
import com.vivid.feature.streaming.RtmpCamera2Factory
import com.vivid.feature.streaming.ReplayLibrary
import com.vivid.feature.streaming.ReplayStorage
import com.vivid.feature.streaming.ReplayThumbnailStore
import com.vivid.feature.streaming.replayStorage
import com.vivid.feature.streaming.StreamingEngineStreamControl
import com.vivid.feature.streaming.source.DisplayFactory
import com.vivid.feature.streaming.source.PlayerFactory
import com.vivid.feature.streaming.source.RtmpDisplay2Factory
import com.vivid.feature.streaming.source.RtmpPlayerFactory
import com.vivid.feature.streaming.source.UvcVideoSource
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class StreamingFeatureBindingModule {

    @Binds
    @Singleton
    abstract fun bindCameraFactory(
        factoryImpl: RtmpCamera2Factory,
    ): CameraFactory

    @Binds
    @Singleton
    abstract fun bindDisplayFactory(
        factoryImpl: RtmpDisplay2Factory,
    ): DisplayFactory

    @Binds
    @Singleton
    abstract fun bindPlayerFactory(
        factoryImpl: RtmpPlayerFactory,
    ): PlayerFactory

    @Binds
    @Singleton
    abstract fun bindUvcFactory(
        factoryImpl: UvcVideoSource,
    ): UvcVideoSource

    @Binds
    @Singleton
    abstract fun bindStreamControl(
        impl: StreamingEngineStreamControl,
    ): StreamControl

    @Binds
    @Singleton
    abstract fun bindReplayThumbnailStore(
        impl: MediaMetadataReplayThumbnailStore,
    ): ReplayThumbnailStore
}

@Module
@InstallIn(SingletonComponent::class)
object StreamingFeatureScopeModule {

    @Provides
    @Singleton
    fun provideStreamControlScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun provideReplayLibrary(
        @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
        thumbnails: ReplayThumbnailStore,
        highlights: HighlightStore,
    ): ReplayLibrary = ReplayLibrary(replayStorage(context), thumbnails, highlights)

    @Provides
    @Singleton
    fun provideHighlightStore(): HighlightStore = HighlightStore()

    @Provides
    @Singleton
    fun provideHighlightClipService(
        @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
        highlights: HighlightStore,
    ): HighlightClipService = HighlightClipService(
        exporter = MediaMuxerClipExporter(),
        publisher = GalleryClipPublisher(context),
        durationReader = MediaMetadataDurationReader(),
        highlights = highlights,
        tempDir = java.io.File(context.cacheDir, "highlight-clips"),
    )
}
