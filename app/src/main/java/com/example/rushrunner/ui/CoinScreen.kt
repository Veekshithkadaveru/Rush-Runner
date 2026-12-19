package com.example.rushrunner.ui

import android.content.Context
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.rushrunner.R
import com.example.rushrunner.rendering.CoinRenderer

@Composable
internal fun CoinScreen(lifecycle: Lifecycle) {
    var fps by remember { mutableStateOf<Int?>(null) }
    Box(Modifier.fillMaxSize().background(Color(0xFF0B1220))) {
        AndroidView(
            factory = { context -> CoinSurfaceView(context, lifecycle) { fps = it } },
            modifier = Modifier.fillMaxSize(),
            onRelease = CoinSurfaceView::release,
        )
        Text(
            text = fps?.let { stringResource(R.string.fps_counter, it) }
                ?: stringResource(R.string.fps_pending),
            modifier = Modifier
                .align(Alignment.TopStart)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(12.dp),
            color = Color(0xFFE2E8F0),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

private class CoinSurfaceView(
    context: Context,
    private val lifecycle: Lifecycle,
    onFpsChanged: (Int?) -> Unit,
) : SurfaceView(context), DefaultLifecycleObserver {
    private val renderer = CoinRenderer(this, onFpsChanged)

    init {
        lifecycle.addObserver(this)
    }

    override fun onResume(owner: LifecycleOwner) = renderer.resume()

    override fun onPause(owner: LifecycleOwner) = renderer.pause()

    override fun onDestroy(owner: LifecycleOwner) = release()

    fun release() {
        lifecycle.removeObserver(this)
        renderer.close()
    }
}
