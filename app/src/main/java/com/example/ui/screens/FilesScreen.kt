package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ConvertedFileItem
import com.example.model.FileCategory
import com.example.ui.components.DirectSharePillButton
import com.example.ui.components.EmptyStudioCard
import com.example.ui.components.FormatBadge
import com.example.ui.components.formatAccentForExtension
import com.example.ui.components.formatFileSize
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.FormatAccents
import com.example.viewmodel.ConverterUiState

@Composable
fun FilesScreen(
    state: ConverterUiState,
    onSelectFilter: (FileCategory) -> Unit,
    onOpenFile: (ConvertedFileItem) -> Unit,
    onSaveFile: (ConvertedFileItem) -> Unit,
    onShareWhatsApp: (ConvertedFileItem) -> Unit,
    onShareEmail: (ConvertedFileItem) -> Unit,
    onShareFile: (ConvertedFileItem) -> Unit,
    onDeleteFile: (ConvertedFileItem) -> Unit,
    onGoToConvert: () -> Unit,
    modifier: Modifier = Modifier
) {
    val filteredFiles = remember(state.convertedFiles, state.selectedFileFilter) {
        if (state.selectedFileFilter == FileCategory.ALL) {
            state.convertedFiles
        } else {
            state.convertedFiles.filter { it.category == state.selectedFileFilter }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.files_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = stringResource(R.string.files_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FileCategory.entries.forEach { category ->
                        FilterChip(
                            selected = state.selectedFileFilter == category,
                            onClick = { onSelectFilter(category) },
                            label = { Text(category.label) },
                            modifier = Modifier.testTag("filter_${category.name.lowercase()}")
                        )
                    }
                }
            }

            if (filteredFiles.isEmpty()) {
                item {
                    EmptyStudioCard(
                        icon = Icons.Filled.FolderOpen,
                        title = stringResource(R.string.files_empty_title),
                        subtitle = stringResource(R.string.files_empty_hint),
                        actionLabel = stringResource(R.string.nav_convert),
                        onAction = onGoToConvert,
                        testTag = "files_go_convert_button"
                    )
                }
            } else {
                items(filteredFiles, key = { it.id }) { item ->
                    ConvertedFileCard(
                        item = item,
                        onOpen = { onOpenFile(item) },
                        onSave = { onSaveFile(item) },
                        onShareWhatsApp = { onShareWhatsApp(item) },
                        onShareEmail = { onShareEmail(item) },
                        onShare = { onShareFile(item) },
                        onDelete = { onDeleteFile(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ConvertedFileCard(
    item: ConvertedFileItem,
    onOpen: () -> Unit,
    onSave: () -> Unit,
    onShareWhatsApp: () -> Unit,
    onShareEmail: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val accent = formatAccentForExtension(item.extension)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FormatBadge(label = item.extension, accentColor = accent)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatFileSize(item.sizeBytes)}  •  ${formatTimestamp(item.createdAtMillis)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DirectSharePillButton(
                    label = stringResource(R.string.action_share_whatsapp),
                    icon = Icons.AutoMirrored.Filled.Chat,
                    accentColor = FormatAccents.Excel,
                    contentDescription = stringResource(R.string.cd_share_whatsapp),
                    onClick = onShareWhatsApp,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("file_whatsapp_${item.extension}")
                )
                DirectSharePillButton(
                    label = stringResource(R.string.action_share_email),
                    icon = Icons.Filled.Email,
                    accentColor = FormatAccents.Word,
                    contentDescription = stringResource(R.string.cd_share_email),
                    onClick = onShareEmail,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("file_email_${item.extension}")
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row {
                    IconButton(
                        onClick = onOpen,
                        modifier = Modifier.testTag("file_open_${item.extension}")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.action_open),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onSave,
                        modifier = Modifier.testTag("file_save_${item.extension}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = stringResource(R.string.action_save_as),
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onShare,
                        modifier = Modifier.testTag("file_share_${item.extension}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = stringResource(R.string.action_share),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("file_delete_${item.extension}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}
