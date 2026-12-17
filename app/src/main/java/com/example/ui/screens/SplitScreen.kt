package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.SplitMode
import com.example.ui.components.EmptyStudioCard
import com.example.ui.components.FormatBadge
import com.example.ui.components.formatFileSize
import com.example.ui.theme.FormatAccents
import com.example.viewmodel.ConverterUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SplitScreen(
    state: ConverterUiState,
    onPickPdf: () -> Unit,
    onClearSource: () -> Unit,
    onSplitModeChange: (SplitMode) -> Unit,
    onTogglePage: (Int) -> Unit,
    onSelectAllPages: (Boolean) -> Unit,
    onRangeInputChange: (String) -> Unit,
    onChunkSizeChange: (Int) -> Unit,
    onOutputNameChange: (String) -> Unit,
    onStartSplit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val src = state.splitSource
    val totalPages = src?.pageCount ?: state.splitThumbnails.size

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.split_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        FormatBadge(label = "PDF AYIR", accentColor = FormatAccents.MergeSplit)
                    }
                    Text(
                        text = stringResource(R.string.split_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (src == null) {
                item {
                    EmptyStudioCard(
                        icon = Icons.Filled.ContentCut,
                        title = stringResource(R.string.split_empty_title),
                        subtitle = stringResource(R.string.split_empty_hint),
                        actionLabel = stringResource(R.string.action_pick_pdf),
                        onAction = onPickPdf,
                        testTag = "split_pick_pdf_empty"
                    )
                }
            } else {
                // Selected PDF summary bar
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PictureAsPdf,
                                contentDescription = null,
                                tint = FormatAccents.Pdf,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = src.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "$totalPages sayfa  •  ${formatFileSize(src.sizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(onClick = onPickPdf) {
                                Text("Değiştir")
                            }
                            TextButton(onClick = onClearSource) {
                                Text(stringResource(R.string.action_clear))
                            }
                        }
                    }
                }

                // Split Mode Chips
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Ayırma Yöntemi",
                                style = MaterialTheme.typography.titleMedium
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = state.splitMode == SplitMode.SELECTED_PAGES,
                                    onClick = { onSplitModeChange(SplitMode.SELECTED_PAGES) },
                                    label = { Text(stringResource(R.string.split_mode_selected)) }
                                )
                                FilterChip(
                                    selected = state.splitMode == SplitMode.PAGE_RANGE,
                                    onClick = { onSplitModeChange(SplitMode.PAGE_RANGE) },
                                    label = { Text(stringResource(R.string.split_mode_range)) }
                                )
                                FilterChip(
                                    selected = state.splitMode == SplitMode.EVERY_PAGE,
                                    onClick = { onSplitModeChange(SplitMode.EVERY_PAGE) },
                                    label = { Text(stringResource(R.string.split_mode_every_page)) }
                                )
                                FilterChip(
                                    selected = state.splitMode == SplitMode.FIXED_CHUNK,
                                    onClick = { onSplitModeChange(SplitMode.FIXED_CHUNK) },
                                    label = { Text(stringResource(R.string.split_mode_fixed)) }
                                )
                            }

                            when (state.splitMode) {
                                SplitMode.PAGE_RANGE -> {
                                    OutlinedTextField(
                                        value = state.splitRangeInput,
                                        onValueChange = onRangeInputChange,
                                        label = { Text(stringResource(R.string.split_range_label)) },
                                        supportingText = { Text("Toplam $totalPages sayfa arasından seçim yapın.") },
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("split_range_input")
                                    )
                                }

                                SplitMode.FIXED_CHUNK -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = stringResource(R.string.split_chunk_label),
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(
                                                onClick = { onChunkSizeChange(state.splitChunkSize - 1) },
                                                enabled = state.splitChunkSize > 1
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Remove,
                                                    contentDescription = "Azalt",
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                            Text(
                                                text = "${state.splitChunkSize}",
                                                style = MaterialTheme.typography.titleMedium,
                                                modifier = Modifier.padding(horizontal = 8.dp)
                                            )
                                            IconButton(
                                                onClick = { onChunkSizeChange(state.splitChunkSize + 1) },
                                                enabled = state.splitChunkSize < totalPages.coerceAtLeast(1)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Add,
                                                    contentDescription = "Artır",
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                    }
                                }

                                SplitMode.EVERY_PAGE -> {
                                    Text(
                                        text = "Her sayfa ayrı bir PDF olarak kaydedilir ve toplu ZIP paketi de oluşturulur.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                SplitMode.SELECTED_PAGES -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${state.selectedSplitPages.size} / $totalPages sayfa seçili",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Row {
                                            TextButton(onClick = { onSelectAllPages(true) }) {
                                                Text(stringResource(R.string.split_select_all))
                                            }
                                            TextButton(onClick = { onSelectAllPages(false) }) {
                                                Text(stringResource(R.string.split_deselect_all))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Live Visual Page Thumbnail Picker
                if (state.splitMode == SplitMode.SELECTED_PAGES) {
                    item {
                        if (state.isLoadingSplitThumbs) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        } else if (state.splitThumbnails.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                state.splitThumbnails.chunked(3).forEachIndexed { rowIdx, rowThumbs ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        rowThumbs.forEachIndexed { colIdx, bmp ->
                                            val pageNum = rowIdx * 3 + colIdx + 1
                                            val isSelected = state.selectedSplitPages.contains(pageNum)
                                            val imgBmp = remember(bmp) { bmp.asImageBitmap() }

                                            Surface(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .aspectRatio(0.73f)
                                                    .clip(MaterialTheme.shapes.medium)
                                                    .clickable { onTogglePage(pageNum) }
                                                    .testTag("split_page_$pageNum"),
                                                shape = MaterialTheme.shapes.medium,
                                                border = BorderStroke(
                                                    width = if (isSelected) 2.5.dp else 1.dp,
                                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                                ),
                                                color = Color.White
                                            ) {
                                                Box(modifier = Modifier.fillMaxSize()) {
                                                    Image(
                                                        bitmap = imgBmp,
                                                        contentDescription = "Sayfa $pageNum",
                                                        contentScale = ContentScale.Fit,
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .padding(4.dp)
                                                    )
                                                    if (isSelected) {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                                                        )
                                                        Icon(
                                                            imageVector = Icons.Filled.CheckCircle,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.primary,
                                                            modifier = Modifier
                                                                .align(Alignment.TopEnd)
                                                                .padding(6.dp)
                                                                .size(22.dp)
                                                                .background(Color.White, CircleShape)
                                                        )
                                                    }
                                                    Surface(
                                                        color = if (isSelected) MaterialTheme.colorScheme.primary else Color(0xCC181A1F),
                                                        shape = RoundedCornerShape(topEnd = 8.dp),
                                                        modifier = Modifier.align(Alignment.BottomStart)
                                                    ) {
                                                        Text(
                                                            text = "S.$pageNum",
                                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                            color = Color.White,
                                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        repeat(3 - rowThumbs.size) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Output name & Split CTA
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedTextField(
                                value = state.splitOutputName,
                                onValueChange = onOutputNameChange,
                                label = { Text(stringResource(R.string.option_output_name)) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("split_output_name_input")
                            )
                            Button(
                                onClick = onStartSplit,
                                enabled = when (state.splitMode) {
                                    SplitMode.SELECTED_PAGES -> state.selectedSplitPages.isNotEmpty()
                                    SplitMode.PAGE_RANGE -> state.splitRangeInput.isNotBlank()
                                    else -> true
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .testTag("start_split_button"),
                                shape = MaterialTheme.shapes.medium
                            ) {
                                Icon(Icons.Filled.ContentCut, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.action_split_now),
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }
    }
}
