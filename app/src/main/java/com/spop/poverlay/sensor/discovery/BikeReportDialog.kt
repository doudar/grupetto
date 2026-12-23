package com.spop.poverlay.sensor.discovery

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.spop.poverlay.overlay.OverlayService
import com.spop.poverlay.ui.theme.greyscale
import kotlinx.coroutines.CancellationException

private val paper = Color(0xFF0B121B)
private val panel = Color(0xFF182635)
private val label = Color(0xFFB8CCDF)
private val accent = Color(0xFF6EE7B7)

@Composable
internal fun GenerateReportButton(generate: suspend () -> BikeReport) {
    var open by remember { mutableStateOf(false) }
    Button({ open = true }, Modifier.heightIn(min = 48.dp)) { Text("Generate Report") }
    if (!open) return
    // Keep the floating ride window out of the photo without stopping any of its work.
    LifecycleResumeEffect(Unit) {
        OverlayService.reportVisible.value = true
        onPauseOrDispose { OverlayService.reportVisible.value = false }
    }
    val close = { open = false }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var report by remember { mutableStateOf<BikeReport?>(null) }
        var failed by remember { mutableStateOf(false) }
        // The live dashboard keeps updating underneath. Only a new button press takes a new snapshot.
        LaunchedEffect(Unit) {
            try {
                report = generate()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
        Surface(Modifier.fillMaxSize().greyscale(), color = paper, contentColor = Color.White) {
            val snapshot = report
            if (snapshot != null) ReportPage(snapshot, close)
            else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                if (!failed) CircularProgressIndicator()
                Text(if (failed) "Could not generate the report. Close and try again."
                    else "Checking sensor services…", Modifier.padding(16.dp))
                OutlinedButton(close) { Text("Close") }
            }
        }
    }
}

@Composable
private fun ReportPage(report: BikeReport, close: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)) {
        val stacked = maxHeight > maxWidth
        // Reserve a line for each key check even on tablets using a large system font.
        val logRows = report.messages.size.coerceIn(3, 6)
        val serviceRows = (16 - report.checks.size - logRows).coerceAtLeast(0)
        val serviceWeight = 1f + report.checks.size + serviceRows
        val font = with(LocalDensity.current) {
            minOf(maxWidth / (if (stacked) 38 else 65),
                (maxHeight - 60.dp) / (if (stacked) 54 else 34)).toSp()
        }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Line("${report.machine} report   ·   ${report.time}", font * 1.22f, weight = FontWeight.Bold)
                    Line(report.version, font * .86f, color = label)
                }
                OutlinedButton({
                    clipboard.setText(AnnotatedString(report.text()))
                    copied = true
                }, colors = ButtonDefaults.outlinedButtonColors(backgroundColor = panel, contentColor = Color.White)) {
                    Line(if (copied) "Copied" else "Copy details", font * .9f)
                }
                Spacer(Modifier.width(10.dp))
                Button(close) { Line("Close", font * .9f, color = LocalContentColor.current) }
            }
            Line(report.status, font * (if (stacked) 1f else 1.22f), color = if (report.connected) accent else Color(0xFFFBBF24),
                weight = FontWeight.Bold)
            if (stacked) {
                DevicePanel(report, font, Modifier.weight(11f).fillMaxWidth())
                ServicePanel(report, serviceRows, font, Modifier.weight(serviceWeight).fillMaxWidth())
            } else {
                Row(Modifier.weight(serviceWeight).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DevicePanel(report, font, Modifier.weight(.44f).fillMaxHeight())
                    ServicePanel(report, serviceRows, font, Modifier.weight(.56f).fillMaxHeight())
                }
            }
            ReportPanel(report.logTitle, font, Modifier.weight(1.25f + logRows).fillMaxWidth()) {
                if (report.messages.isEmpty()) Line("No sensor events in this session", font, color = label)
                report.messages.takeLast(logRows).forEach { message ->
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Line(message.substringBefore(' '), font, color = label)
                        Spacer(Modifier.width(16.dp))
                        Line(message.substringAfter(' '), font)
                    }
                }
                if (report.messages.size < logRows) Spacer(Modifier.weight((logRows - report.messages.size).toFloat()))
            }
        }
    }
}

@Composable
private fun DevicePanel(report: BikeReport, font: TextUnit, modifier: Modifier) {
    ReportPanel("${report.machine} & tablet", font, modifier) {
        for ((key, value) in report.device) Field(key, value, font)
    }
}

@Composable
private fun ServicePanel(report: BikeReport, rows: Int, font: TextUnit, modifier: Modifier) {
    val extra = (report.services.size - rows).coerceAtLeast(0)
    val title = if (extra == 0) "Sensor services" else "Sensor services   ·   +$extra in Copy details"
    ReportPanel(title, font, modifier) {
        for ((key, value) in report.checks) Field(key, value, font)
        Divider(color = label.copy(alpha = .35f))
        report.services.take(rows).forEach {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Line(it, font * .94f)
            }
        }
        if (report.services.size < rows) Spacer(Modifier.weight((rows - report.services.size).toFloat()))
    }
}

@Composable
private fun ReportPanel(title: String, font: TextUnit, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(10.dp), color = panel) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 5.dp)) {
            Line(title, font * 1.04f, color = accent, weight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun ColumnScope.Field(key: String, value: String, font: TextUnit) {
    Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Line(key, font, Modifier.fillMaxWidth(.23f), color = label)
        Line(value, font, weight = FontWeight.Medium)
    }
}

@Composable
private fun Line(text: String, size: TextUnit, modifier: Modifier = Modifier,
    color: Color = Color.White, weight: FontWeight = FontWeight.Normal) {
    Text(text, modifier, color = color, fontSize = size, lineHeight = size * 1.16f, fontWeight = weight,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}
