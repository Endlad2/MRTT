package com.wdtt.client

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale

@Composable
internal fun ConnectionHome(
    settingsStore: SettingsStore,
    openProfiles: () -> Unit,
    onConnectRequested: () -> Unit,
) {
    val context = LocalContext.current
    val peer by settingsStore.peer.collectAsStateWithLifecycle(initialValue = null)
    val running by TunnelManager.running.collectAsStateWithLifecycle()
    val starting by TunnelManager.isConnecting.collectAsStateWithLifecycle()
    val reconnecting by TunnelManager.isReconnecting.collectAsStateWithLifecycle()
    val stats by TunnelManager.stats.collectAsStateWithLifecycle()
    val traffic by TunnelManager.trafficRates.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val busy = starting || reconnecting
    val action = when {
        running || busy -> "Отключить"
        peer.isNullOrBlank() -> "Выбрать профиль"
        else -> "Подключить"
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            onClick = {
                when {
                    running || busy -> TunnelControl.stop(context)
                    peer.isNullOrBlank() -> openProfiles()
                    else -> MainActivity.currentActivity?.prepareVpnThen {
                        onConnectRequested()
                        TunnelControl.startFromSavedSettings(context)
                    }
                }
            },
            enabled = peer != null || running || busy,
            shape = CircleShape,
            color = if (running) colors.primary else colors.surface,
            contentColor = if (running) colors.onPrimary else colors.primary,
            border = BorderStroke(1.dp, colors.outlineVariant),
            modifier = Modifier.size(152.dp),
        ) {
            androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(64.dp), strokeWidth = 2.dp)
                }
                Icon(Icons.Filled.PowerSettingsNew, contentDescription = action, modifier = Modifier.size(44.dp))
            }
        }
        Text(
            when {
                reconnecting -> "Переподключение…"
                starting -> "Подключение…"
                running -> "Подключено"
                else -> "Отключено"
            },
            style = MaterialTheme.typography.titleLarge,
        )
        TextButton(onClick = openProfiles) { Text(peer.orEmpty().ifBlank { "Выбрать профиль" }) }
        if (running) {
            TrafficChart(traffic)
            Text(stats, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun TrafficChart(samples: List<Pair<Long, Long>>) {
    val (download, upload) = samples.lastOrNull() ?: (0L to 0L)
    val colors = MaterialTheme.colorScheme
    val downloadColor = colors.primary
    val uploadColor = colors.outline
    val available = samples.maxOfOrNull { maxOf(it.first, it.second) }?.coerceAtLeast(1L) ?: 1L
    Text(
        String.format(Locale.getDefault(), "↓ %.2f   ↑ %.2f Мбит/с", download * 0.000008, upload * 0.000008),
        style = MaterialTheme.typography.bodyMedium,
    )
    Canvas(Modifier.fillMaxWidth().height(64.dp)) {
        fun line(uploadLine: Boolean): Path {
            val path = Path()
            val step = size.width / 39
            samples.forEachIndexed { index, sample ->
                val value = if (uploadLine) sample.second else sample.first
                val x = size.width - (samples.lastIndex - index) * step
                val y = size.height - size.height * (value.toDouble() / available).toFloat()
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            return path
        }
        drawPath(line(true), uploadColor, style = Stroke(1.5.dp.toPx()))
        drawPath(line(false), downloadColor, style = Stroke(2.dp.toPx()))
    }
}
