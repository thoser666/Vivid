package com.vivid.feature.playback

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.vivid.core.ui.theme.VividSpacing
import com.vivid.feature.streaming.R

@Composable
fun PlaybackScreen(
    navController: NavController,
    streamUrl: String? = null,
    viewModel: PlaybackViewModel = hiltViewModel(),
) {
    val currentStreamUrl by viewModel.currentStreamUrl.collectAsState()

    LaunchedEffect(streamUrl) {
        streamUrl?.let { viewModel.setStreamUrl(it) }
    }

    // Kein Scaffold: Root paddet selbst auf die System-Bars (Edge-to-Edge).
    Column(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
        // Stream Player
        currentStreamUrl?.let { url ->
            StreamPlayer(
                streamUrl = url,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f),
            )
        }

        // Controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(VividSpacing.x4),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            Button(onClick = { /* Previous stream */ }) {
                Text(stringResource(R.string.playback_previous))
            }
            Button(onClick = { viewModel.togglePlayback() }) {
                Text(stringResource(R.string.playback_play_pause))
            }
            Button(onClick = { /* Next stream */ }) {
                Text(stringResource(R.string.playback_next))
            }
        }
    }
}
