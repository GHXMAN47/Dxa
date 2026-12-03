package app.absentmotion.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.ai.BackgroundAiManager
import app.absentmotion.ui.theme.Am

/** Compact label for a running background job, e.g. `Twixtor 64%`. */
fun BackgroundAiManager.JobInfo.badge(): String {
    val percent = (progress * 100).toInt().coerceIn(0, 100)
    val name = taskName.ifEmpty { key.taskType }
    return "$name $percent%"
}

/** Floating progress pill shown at the bottom of the Home screen while background jobs run. */
@Composable
fun BackgroundJobsOverlay(modifier: Modifier = Modifier) {
    val states by BackgroundAiManager.states.collectAsState()
    val turboMode by BackgroundAiManager.turboMode.collectAsState()
    val pausedByUser by BackgroundAiManager.isPausedByUser.collectAsState()
    val autoPaused by BackgroundAiManager.isAutoPaused.collectAsState()
    val running = states.values.filter { it.running }
    if (running.isEmpty()) return
    val percent = (running.sumOf { it.progress.toDouble() } / running.size * 100).toInt().coerceIn(0, 100)
    val label = if (running.size == 1) running.first().badge() else "${stringResource(R.string.ai)} $percent%"
    val status = when {
        pausedByUser -> "Paused"
        autoPaused -> "Paused (Editing)"
        turboMode -> "Turbo"
        else -> "Background"
    }
    Row(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black.copy(alpha = 0.78f))
            .clickable { /* tap-to-view/cancel */ }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column {
            Text(label, color = Color.White, fontSize = 12.sp)
            Text(status, color = Am.OnDarkDim, fontSize = 10.sp)
        }
        Box(
            Modifier
                .clip(CircleShape)
                .background(if (pausedByUser) Am.Accent else Color.White.copy(alpha = 0.16f))
                .clickable { BackgroundAiManager.togglePause() }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (pausedByUser) "Resume" else "Pause",
                color = if (pausedByUser) Am.OnAccent else Color.White,
                fontSize = 11.sp,
            )
        }
        Box(
            Modifier
                .clip(CircleShape)
                .background(if (turboMode) Am.Accent else Color.White.copy(alpha = 0.16f))
                .clickable { BackgroundAiManager.toggleTurbo() }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Turbo",
                color = if (turboMode) Am.OnAccent else Color.White,
                fontSize = 11.sp,
            )
        }
        Box(
            Modifier.clip(CircleShape).background(Am.Accent).clickable { BackgroundAiManager.cancelAll() }.padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.cancel), color = Am.OnAccent, fontSize = 11.sp) }
    }
}

/** Per-project badge shown on a project card, e.g. `Twixtor 64%`. */
@Composable
fun BackgroundJobBadge(projectId: String, modifier: Modifier = Modifier) {
    val states by BackgroundAiManager.states.collectAsState()
    val canonicalId = BackgroundAiManager.normalizeProjectId(projectId)
    val job = states.values.filter { it.running && BackgroundAiManager.normalizeProjectId(it.key.projectId) == canonicalId }.maxByOrNull { it.progress } ?: return
    val percent = (job.progress * 100).toInt().coerceIn(0, 100)
    val name = job.taskName.ifEmpty { job.key.taskType }
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Am.Accent)
            .clickable { BackgroundAiManager.cancel(job.key) }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) { Text("$name $percent%", color = Am.OnAccent, fontSize = 11.sp) }
}
