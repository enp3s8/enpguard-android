// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.enpguard.app.ui.components.M3Card
import org.enpguard.app.ui.components.M3Divider
import org.enpguard.app.ui.components.M3PrimaryButton
import org.enpguard.app.ui.components.M3SectionLabel
import org.enpguard.app.ui.i18n.AppStrings
import org.enpguard.app.ui.theme.AppTheme
import org.enpguard.model.UnlockReport
import org.enpguard.model.UnlockResult

@Composable
fun DiagnosticsScreen(
    strings: AppStrings,
    report: UnlockReport?,
    testing: Boolean,
    onRunUnlockTest: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val palette = AppTheme.palette

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "exit_summary") {
            M3Card {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = strings.labelExitIp,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                            Text(
                                text = if (report != null) {
                                    buildString {
                                        append(report.exitIp.ifBlank { "—" })
                                        if (report.exitLoc.isNotBlank()) append(" · ${report.exitLoc}")
                                    }
                                } else {
                                    "—"
                                },
                                style = AppTheme.tabularStyle(16.sp, FontWeight.SemiBold, colors.onSurface),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (report != null) {
                            val badgeFg = if (report.viaProxy) palette.ok else colors.onSurfaceVariant
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(badgeFg.copy(alpha = 0.14f))
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = if (report.viaProxy) strings.labelViaVpn else strings.labelDirectConn,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = badgeFg,
                                )
                            }
                        }
                    }

                    if (report == null) {
                        Text(
                            text = strings.labelNoUnlockYet,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    } else {
                        val okCount = report.results.count { it.status == "available" }
                        Text(
                            text = "$okCount / ${report.results.size} OK",
                            style = AppTheme.tabularStyle(13.sp, FontWeight.SemiBold, palette.ok),
                        )
                    }

                    M3PrimaryButton(
                        text = if (testing) "…" else strings.btnRunUnlock,
                        onClick = onRunUnlockTest,
                        enabled = !testing,
                        icon = Icons.Outlined.TravelExplore,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        if (report != null) {
            val grouped = listOf(
                "ai" to strings.labelCatAi,
                "streaming" to strings.labelCatStreaming,
                "media" to strings.labelCatMedia,
            )
            grouped.forEach { (category, title) ->
                val itemsForCat = report.results.filter { it.category == category }
                if (itemsForCat.isNotEmpty()) {
                    item(key = "cat_header_$category") {
                        Spacer(Modifier.height(2.dp))
                        M3SectionLabel(
                            title = title,
                            trailing = {
                                Text(
                                    text = "${itemsForCat.count { it.status == "available" }}/${itemsForCat.size}",
                                    style = AppTheme.tabularStyle(12.sp, FontWeight.Medium, colors.onSurfaceVariant),
                                )
                            },
                        )
                    }
                    item(key = "cat_$category") {
                        M3Card {
                            itemsForCat.forEachIndexed { idx, res ->
                                UnlockResultRow(res)
                                if (idx < itemsForCat.lastIndex) M3Divider()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnlockResultRow(res: UnlockResult) {
    val colors = MaterialTheme.colorScheme
    val palette = AppTheme.palette
    val statusColor = when (res.status) {
        "available" -> palette.ok
        "partial" -> palette.warn
        "blocked" -> colors.error
        else -> colors.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(statusColor),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = res.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
            )
            val meta = buildString {
                if (res.detail.isNotBlank()) append(res.detail)
                if (res.region.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(res.region)
                }
                if (res.latencyMs > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("${res.latencyMs}ms")
                }
            }
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = AppTheme.tabularStyle(12.sp, FontWeight.Normal, colors.onSurfaceVariant),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(statusColor.copy(alpha = 0.14f))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(
                text = res.status,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = statusColor,
            )
        }
    }
}
