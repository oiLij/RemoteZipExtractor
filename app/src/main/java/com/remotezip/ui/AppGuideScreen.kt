package com.remotezip.extractor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppGuideScreen(
    onBack: () -> Unit,
    onReplayWelcomeSetup: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("App Guide") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "How to Use RemoteZipExtractor",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            // 1. Single Mode
            GuideVisualCard(
                stepBadge = "1. SINGLE MODE",
                title = "Extract Specific Files from One ZIP",
                steps = listOf(
                    "Select the [Single] mode tab at the top.",
                    "Paste one direct HTTP/HTTPS ZIP URL.",
                    "Tap [Inspect] to read the file list without downloading the whole archive.",
                    "Tick the episodes you want and tap [Download]."
                ),
                visualMockup = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MiniUiPill("Single", highlighted = true)
                        MiniUiPill("Multi", highlighted = false)
                        Text("→", fontWeight = FontWeight.Bold)
                        MiniUiPill("Paste URL", highlighted = false)
                        Text("→", fontWeight = FontWeight.Bold)
                        MiniUiPill("Inspect", highlighted = true)
                    }
                }
            )

            // 2. Multi Mode
            GuideVisualCard(
                stepBadge = "2. MULTI MODE",
                title = "Merge Split Season ZIPs into One List",
                steps = listOf(
                    "Switch to the [Multi] mode tab.",
                    "Paste 2 or more split-part ZIP URLs (one per line).",
                    "Tap [Inspect All]. Confirm or rename the detected season name (e.g., Naruto S04).",
                    "Always give each show and season a unique name so progress folders never collide.",
                    "All episodes merge and auto-sort into one clean list."
                ),
                visualMockup = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MiniUiPill("Multi", highlighted = true)
                            MiniUiPill("2+ Links", highlighted = false)
                            Text("→", fontWeight = FontWeight.Bold)
                            MiniUiPill("Name: Naruto S04", highlighted = true)
                        }
                        Text(
                            text = "Ep01 + Ep02 + Ep03 merged & sorted automatically",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            )

            // 3. Split Recent History
            GuideVisualCard(
                stepBadge = "3. RECENT SESSIONS",
                title = "Resume Single or Multi Seasons Fast",
                steps = listOf(
                    "Tapping [New / Clear] or switching modes saves your active session automatically.",
                    "Tap [Recent] in the top bar or check the Recent section inside Multi Mode.",
                    "Use the [Single | Multi] tabs to switch histories.",
                    "Tap any saved card to reload episodes and partial progress. Use [⋮] to Rename or Remove."
                ),
                visualMockup = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MiniUiPill("Recent", highlighted = true)
                        Text("→", fontWeight = FontWeight.Bold)
                        MiniUiPill("Single | Multi", highlighted = true)
                        Text("→", fontWeight = FontWeight.Bold)
                        MiniUiPill("Tap to Resume", highlighted = false)
                    }
                }
            )

            // 4. Replace Expired Links
            GuideVisualCard(
                stepBadge = "4. FIX EXPIRED LINKS",
                title = "Swap Broken CDN Links Without Losing Progress",
                steps = listOf(
                    "Open your saved Multi session from Recent.",
                    "Look for any link marked with a red [Expired] or [Failed] badge.",
                    "Tap that link row and paste the new mirror URL.",
                    "Already downloaded episodes stay untouched; remaining episodes resume."
                ),
                visualMockup = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    "Expired • Tap to fix",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                        Text("→", fontWeight = FontWeight.Bold)
                        MiniUiPill("Paste New URL", highlighted = true)
                    }
                }
            )

            // 5. Battery, Storage & Workers
            GuideVisualCard(
                stepBadge = "5. SPEED & STABILITY",
                title = "Keep Large Background Downloads Alive",
                steps = listOf(
                    "Enable Unrestricted Battery so Android does not pause background downloads.",
                    "Grant Manage All Files access so episodes write cleanly to your chosen folder.",
                    "Adjust Parallel Workers in Settings (3–4 workers is ideal on mobile hotspot)."
                ),
                visualMockup = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "Unrestricted Battery + All Files Access",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            )

            OutlinedButton(
                onClick = onReplayWelcomeSetup,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Open Permissions & Welcome Setup")
            }
        }
    }
}

@Composable
private fun GuideVisualCard(
    stepBadge: String,
    title: String,
    steps: List<String>,
    visualMockup: @Composable () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stepBadge,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            // Compact Visual UI Preview Box
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(8.dp)
                    )
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .padding(10.dp)
            ) {
                visualMockup()
            }

            steps.forEachIndexed { idx, line ->
                Text(
                    text = "${idx + 1}. $line",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun MiniUiPill(label: String, highlighted: Boolean) {
    Surface(
        color = if (highlighted) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (highlighted) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
