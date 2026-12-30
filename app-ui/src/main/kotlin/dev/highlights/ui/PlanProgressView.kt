package dev.highlights.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Un plan calculé en moins que cela ne s'annonce pas : l'utilisateur n'a pas attendu. */
internal val PLAN_NOTICE = 3.seconds

/**
 * Premier calcul du plan, rien d'autre à montrer : ce qui se fait, l'avancement, le temps écoulé et ce qui reste, et de
 * quoi arrêter. Une roue seule laissait croire à un calcul sans fin (« it seemed infinite », 30/12, 195 kills). Le temps
 * écoulé avance même quand l'étape ne dit rien.
 */
@Composable
internal fun PlanProgress(plan: MontagePlanState, actions: UiActions) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(plan.since) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val elapsed = (now - plan.since).coerceAtLeast(0).milliseconds
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("ui.musicEditor.planning"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(I18n.percent(plan.fraction), style = MaterialTheme.typography.titleMedium, color = Palette.accent)
            }
            LinearProgressIndicator(
                progress = { plan.fraction.toFloat() },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                color = Palette.accent,
                trackColor = Palette.surfaceHigh,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Text(plan.stage, style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    timeLine(elapsed, plan.eta), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = actions::cancelMontagePlan) { Text(tr("ui.common.cancel")) }
            }
            Text(tr("ui.plan.firstTime"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
        }
    }
}

private fun timeLine(elapsed: Duration, eta: Duration?): String =
    eta?.let { tr("ui.job.time", "elapsed" to elapsed, "remaining" to it) } ?: tr("ui.job.timeEstimating", "elapsed" to elapsed)

/** Avancement du travail en cours (plan, sinon traitement de la file) pour le titre de la fenêtre ; null : rien. */
internal fun UiState.workFraction(): Double? =
    montage?.plan?.takeIf { it.loading }?.fraction ?: jobs.firstOrNull { it.status == JobStatus.RUNNING }?.fraction ?: job?.fraction
