package com.lijesh.remotezip.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.remotezip.extractor.data.SessionNameHelper

@Composable
fun ConfirmSessionNameDialog(
    initialDetectedName: String,
    isDuplicateCheck: (String) -> Boolean,
    title: String = "Confirm Season / Session Name",
    confirmLabel: String = "Save & Continue",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var nameInput by remember(initialDetectedName) { mutableStateOf(initialDetectedName) }
    val sanitized = remember(nameInput) { SessionNameHelper.sanitizeFolderName(nameInput) }
    val isDuplicate = remember(sanitized) { isDuplicateCheck(sanitized) }
    val isEmpty = sanitized.isBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Edit, contentDescription = null) },
        title = {
            Text(text = title, style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    singleLine = true,
                    isError = isDuplicate || isEmpty,
                    label = { Text("Detected name — rename as you wish") },
                    placeholder = { Text("e.g. Naruto S04") },
                    modifier = Modifier.fillMaxWidth()
                )

                if (isDuplicate) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "This name already exists in Multi Recent. Use a unique show or season name.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = "Tip: Do not give the exact same name to two different shows, or the same season number to two different seasons. Folders and episode progress are tracked by this name.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(sanitized) },
                enabled = !isEmpty && !isDuplicate
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun ReplaceExpiredLinkDialog(
    oldUrl: String,
    onDismiss: () -> Unit,
    onReplace: (String) -> Unit
) {
    var newUrl by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Refresh, contentDescription = null) },
        title = { Text("Replace Expired / Broken Link") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Old URL: ${oldUrl.take(55)}${if (oldUrl.length > 55) "..." else ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = newUrl,
                    onValueChange = { newUrl = it },
                    label = { Text("Paste fresh mirror ZIP URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Completed episodes stay safe. Only unfinished files from this archive will resume.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onReplace(newUrl.trim()) },
                enabled = newUrl.trim().startsWith("http", ignoreCase = true)
            ) {
                Text("Update Link")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
