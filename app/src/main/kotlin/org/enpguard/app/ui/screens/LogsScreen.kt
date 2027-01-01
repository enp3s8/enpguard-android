// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.enpguard.app.ui.components.M3Card
import org.enpguard.app.ui.components.M3SegmentedControl
import org.enpguard.app.ui.components.M3TonalButton
import org.enpguard.app.ui.i18n.AppStrings
import org.enpguard.app.ui.theme.AppTheme
import org.enpguard.model.LogEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogsScreen(
    strings: AppStrings,
    logs: List<LogEntry>,
    onClearLogs: () -> Unit,
    onCopied: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val palette = AppTheme.palette
    val context = LocalContext.current

    var sourceFilter by remember { mutableStateOf("all") }
    var paused by remember { mutableStateOf(false) }
    var frozenLogs by remember { mutableStateOf<List<LogEntry>>(emptyList()) }

    val activeLogs = if (paused) frozenLogs else logs
    val filtered = remember(activeLogs, sourceFilter) {
        val base = if (sourceFilter == "all") {
            activeLogs
        } else {
            activeLogs.filter { it.source.equals(sourceFilter, ignoreCase = true) }
        }
        base.asReversed()
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        M3SegmentedControl(
            options = listOf(
                "all" to strings.labelAllLogs,
                "vpn" to "VPN",
                "xray" to "Xray",
                "mihomo" to "Mihomo",
            ),
            selected = sourceFilter,
            onSelect = { sourceFilter = it },
            modifier = Modifier.fillMaxWidth(),
            height = 38.dp,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            M3TonalButton(
                text = if (paused) strings.btnResume else strings.btnPause,
                onClick = {
                    if (!paused) {
                        frozenLogs = logs
                        paused = true
                    } else {
                        paused = false
                    }
                },
                icon = if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                modifier = Modifier.weight(1f),
            )
            M3TonalButton(
                text = strings.btnCopy,
                onClick = {
                    val dump = filtered.asReversed().joinToString("\n") { e ->
                        val ts = timeFmt.format(Date(e.timeEpochMs))
                        "$ts [${e.source}/${e.level}] ${e.line}"
                    }
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    if (cm != null) {
                        val clip = ClipData.newPlainText("EnpGuard Logs", dump)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            clip.description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                        cm.setPrimaryClip(clip)
                    }
                    onCopied(strings.labelCopied)
                },
                enabled = filtered.isNotEmpty(),
                icon = Icons.Outlined.ContentCopy,
                modifier = Modifier.weight(1f),
            )
            M3TonalButton(
                text = strings.btnClear,
                onClick = {
                    frozenLogs = emptyList()
                    onClearLogs()
                },
                enabled = activeLogs.isNotEmpty(),
                icon = Icons.Outlined.DeleteSweep,
                modifier = Modifier.weight(1f),
            )
        }

        M3Card(
            modifier = Modifier.weight(1f),
            containerColor = colors.surfaceContainerLowest,
        ) {
            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = strings.labelNoLogsYet,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(filtered, key = { it.seq }) { entry ->
                        val tagColor = when {
                            entry.level.equals("error", ignoreCase = true) -> colors.error
                            entry.level.equals("warning", ignoreCase = true) -> palette.warn
                            entry.source.equals("xray", ignoreCase = true) -> colors.primary
                            entry.source.equals("mihomo", ignoreCase = true) -> colors.tertiary
                            else -> colors.secondary
                        }
                        val lineColor = when {
                            entry.level.equals("error", ignoreCase = true) -> colors.error
                            entry.level.equals("warning", ignoreCase = true) -> palette.warn
                            else -> colors.onSurface.copy(alpha = 0.9f)
                        }
                        val ts = timeFmt.format(Date(entry.timeEpochMs))
                        Text(
                            text = buildAnnotatedString {
                                withStyle(SpanStyle(color = colors.onSurfaceVariant.copy(alpha = 0.7f))) {
                                    append("$ts ")
                                }
                                withStyle(SpanStyle(color = tagColor, fontWeight = FontWeight.SemiBold)) {
                                    append("[${entry.source}] ")
                                }
                                withStyle(SpanStyle(color = lineColor)) {
                                    append(entry.line)
                                }
                            },
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}
