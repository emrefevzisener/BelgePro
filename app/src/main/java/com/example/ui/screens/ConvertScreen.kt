package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ImageQualityOption
import com.example.model.JpgExtensionOption
import com.example.model.PageSizeOption
import com.example.model.TargetFormat
import com.example.ui.components.FormatBadge
import com.example.ui.components.formatAccentForExtension
import com.example.ui.components.formatFileSize
import com.example.ui.theme.FormatAccents
import com.example.viewmodel.ConverterUiState

data class QuickPreset(
    val label: String,
    val targetFormat: TargetFormat,
    val pickImages: Boolean,
    val accent: Color
)

private val QUICK_PRESETS = listOf(
    QuickPreset("PDF → Word", TargetFormat.DOCX, pickImages = false, FormatAccents.Word),
    QuickPreset("Tarama / Görsel → Word", TargetFormat.DOCX, pickImages = true, FormatAccents.Image),
    QuickPreset("Word → PDF", TargetFormat.PDF, pickImages = false, FormatAccents.Pdf),
    QuickPreset("PDF → Excel", TargetFormat.XLSX, pickImages = false, FormatAccents.Excel),
    QuickPreset("Görsel → PDF (OCR)", TargetFormat.PDF, pickImages = true, FormatAccents.Pdf),
    QuickPreset("Excel → PowerPoint", TargetFormat.PPTX, pickImages = false, FormatAccents.PowerPoint),
    QuickPreset("PNG ↔ JPG", TargetFormat.JPG, pickImages = true, FormatAccents.MergeSplit)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConvertScreen(
    state: ConverterUiState,
    onSelectTargetFormat: (TargetFormat) -> Unit,
    onQuickPresetClick: (QuickPreset) -> Unit,
    onPickAnyDocument: () -> Unit,
    onPickImages: () -> Unit,
    onRemoveSource: (String) -> Unit,
    onClearSources: () -> Unit,
    onToggleAdvancedOptions: () -> Unit,
    onPageSizeChange: (PageSizeOption) -> Unit,
    onImageQualityChange: (ImageQualityOption) -> Unit,
    onJpgExtensionChange: (JpgExtensionOption) -> Unit,
    onEnableOcrChange: (Boolean) -> Unit,
    onPreserveVisualsChange: (Boolean) -> Unit,
    onOutputNameChange: (String) -> Unit,
    onStartConversion: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 780.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Sleek Editorial Studio Hero Banner
            item {
                HeroStudioCard()
            }

            // 2. One-Tap Quick-Start Strip
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.section_quick_actions),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QUICK_PRESETS.forEach { preset ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = preset.accent.copy(alpha = 0.11f),
                                border = BorderStroke(1.dp, preset.accent.copy(alpha = 0.30f)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onQuickPresetClick(preset) }
                                    .testTag("preset_${preset.targetFormat.extension}_${preset.pickImages}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = if (preset.pickImages) Icons.Filled.DocumentScanner else Icons.Filled.AutoAwesome,
                                        contentDescription = null,
                                        tint = preset.accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = preset.label,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = preset.accent
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. STEP 1 — Pick Any Source File(s)
            item {
                StepContainerCard(
                    stepNumber = 1,
                    title = stringResource(R.string.step_1_title),
                    subtitle = stringResource(R.string.step_1_subtitle),
                    isCompleted = state.convertSources.isNotEmpty(),
                    trailing = if (state.convertSources.isNotEmpty()) {
                        {
                            TextButton(onClick = onClearSources) {
                                Text(stringResource(R.string.action_clear))
                            }
                        }
                    } else null
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PickerActionTile(
                            icon = Icons.Filled.UploadFile,
                            title = stringResource(R.string.action_pick_any_doc),
                            subtitle = "Word, Excel, PPT, PDF, RTF, CSV",
                            accent = FormatAccents.Word,
                            onClick = onPickAnyDocument,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pick_any_doc_button")
                        )
                        PickerActionTile(
                            icon = Icons.Filled.AddPhotoAlternate,
                            title = stringResource(R.string.action_pick_images),
                            subtitle = "JPG, PNG, WebP, Taranmış",
                            accent = FormatAccents.Image,
                            onClick = onPickImages,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pick_images_button")
                        )
                    }

                    if (state.convertSources.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.convertSources.forEach { src ->
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        FormatBadge(
                                            label = src.extension.ifBlank { "DOSYA" },
                                            accentColor = formatAccentForExtension(src.extension)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = src.displayName,
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val meta = buildString {
                                                append(formatFileSize(src.sizeBytes))
                                                src.pageCount?.let { append("  •  $it sayfa") }
                                            }
                                            Text(
                                                text = meta,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(onClick = { onRemoveSource(src.id) }) {
                                            Icon(
                                                imageVector = Icons.Filled.Close,
                                                contentDescription = stringResource(R.string.cd_remove_item),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. STEP 2 — Pick Any Target Format (Universal 9-Format Matrix!)
            item {
                StepContainerCard(
                    stepNumber = 2,
                    title = stringResource(R.string.step_2_title),
                    subtitle = stringResource(R.string.step_2_subtitle),
                    isCompleted = true
                ) {
                    val formats = TargetFormat.entries
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        formats.chunked(3).forEach { rowFormats ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowFormats.forEach { fmt ->
                                    TargetFormatTile(
                                        format = fmt,
                                        selected = state.targetFormat == fmt,
                                        onClick = { onSelectTargetFormat(fmt) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                repeat(3 - rowFormats.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }

                    // Friendly OCR & Fidelity reassurance strip
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DocumentScanner,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.fidelity_reassurance_banner),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
            }

            // 5. STEP 3 — Clean Primary Convert CTA + Expandable Advanced Options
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
                        // Conversion Route Summary Pill
                        if (state.convertSources.isNotEmpty()) {
                            val srcExt = state.convertSources.first().extension.uppercase().ifBlank { "DOSYA" }
                            val dstExt = if (state.targetFormat == TargetFormat.JPG) {
                                state.jpgExtension.ext.uppercase()
                            } else {
                                state.targetFormat.badgeLabel
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                FormatBadge(
                                    label = if (state.convertSources.size > 1) "${state.convertSources.size}× $srcExt" else srcExt,
                                    accentColor = formatAccentForExtension(srcExt)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                FormatBadge(
                                    label = dstExt,
                                    accentColor = formatAccentForExtension(dstExt)
                                )
                            }
                        }

                        // Primary Convert Button
                        Button(
                            onClick = onStartConversion,
                            enabled = state.convertSources.isNotEmpty(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .testTag("start_convert_button"),
                            shape = MaterialTheme.shapes.medium,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Text(
                                text = stringResource(R.string.action_convert_now),
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        // Collapsible Advanced Settings Row (keeps default screen uncluttered!)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onToggleAdvancedOptions)
                                .padding(horizontal = 4.dp, vertical = 8.dp)
                                .testTag("toggle_advanced_options"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Tune,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.advanced_options_toggle),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = if (state.advancedOptionsExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = state.advancedOptionsExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                                // OCR Switch
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.option_ocr_title),
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Text(
                                            text = stringResource(R.string.option_ocr_hint),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Switch(
                                        checked = state.enableOcr,
                                        onCheckedChange = onEnableOcrChange,
                                        modifier = Modifier.testTag("enable_ocr_switch")
                                    )
                                }

                                // Visual Reference Switch for Word/PowerPoint
                                if (state.targetFormat == TargetFormat.DOCX || state.targetFormat == TargetFormat.PPTX) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.option_preserve_visual),
                                                style = MaterialTheme.typography.titleSmall
                                            )
                                            Text(
                                                text = stringResource(R.string.option_preserve_visual_hint),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Switch(
                                            checked = state.preserveVisualsInOffice,
                                            onCheckedChange = onPreserveVisualsChange,
                                            modifier = Modifier.testTag("preserve_visuals_switch")
                                        )
                                    }
                                }

                                // Page Size (when generating PDF)
                                if (state.targetFormat == TargetFormat.PDF) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = stringResource(R.string.option_page_size),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            PageSizeOption.entries.forEach { sizeOpt ->
                                                FilterChip(
                                                    selected = state.pageSize == sizeOpt,
                                                    onClick = { onPageSizeChange(sizeOpt) },
                                                    label = { Text(sizeOpt.label) }
                                                )
                                            }
                                        }
                                    }
                                }

                                // Image Resolution & JPG/JPEG Extension
                                if (state.targetFormat == TargetFormat.JPG ||
                                    state.targetFormat == TargetFormat.PNG ||
                                    state.targetFormat == TargetFormat.WEBP
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = stringResource(R.string.option_image_quality),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ImageQualityOption.entries.forEach { q ->
                                                FilterChip(
                                                    selected = state.imageQuality == q,
                                                    onClick = { onImageQualityChange(q) },
                                                    label = { Text(q.label) }
                                                )
                                            }
                                        }
                                        if (state.targetFormat == TargetFormat.JPG) {
                                            Text(
                                                text = stringResource(R.string.option_jpg_ext),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                JpgExtensionOption.entries.forEach { extOpt ->
                                                    FilterChip(
                                                        selected = state.jpgExtension == extOpt,
                                                        onClick = { onJpgExtensionChange(extOpt) },
                                                        label = { Text(extOpt.label) }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = state.convertOutputName,
                                    onValueChange = onOutputNameChange,
                                    label = { Text(stringResource(R.string.option_output_name)) },
                                    placeholder = { Text("otomatik_dosya_adi") },
                                    suffix = {
                                        val ext = if (state.targetFormat == TargetFormat.JPG) {
                                            ".${state.jpgExtension.ext}"
                                        } else {
                                            ".${state.targetFormat.extension}"
                                        }
                                        Text(ext, style = MaterialTheme.typography.labelMedium)
                                    },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("convert_output_name_input")
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun HeroStudioCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondary)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(138.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_hero_converter_1797446282614),
                contentDescription = stringResource(R.string.cd_hero_art),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color(0xF01A233A),
                                Color(0xD41A233A),
                                Color(0x551A233A)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = Color.White.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.badge_offline_engine),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        color = Color(0xCC16804D),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.badge_editable_office),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.hero_title),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = Color.White
                    )
                    Text(
                        text = stringResource(R.string.hero_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.90f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun StepContainerCard(
    stepNumber: Int,
    title: String,
    subtitle: String,
    isCompleted: Boolean,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(
                            if (isCompleted) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "$stepNumber",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (isCompleted) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (trailing != null) trailing()
            }
            content()
        }
    }
}

@Composable
private fun PickerActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = accent.copy(alpha = 0.09f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.30f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TargetFormatTile(
    format: TargetFormat,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (titleRes, icon, accent) = formatTileMeta(format)
    val bg = if (selected) accent.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.65f)
    val border = if (selected) accent else MaterialTheme.colorScheme.outlineVariant

    Surface(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .testTag("target_format_${format.extension}"),
        shape = MaterialTheme.shapes.medium,
        color = bg,
        border = BorderStroke(if (selected) 2.dp else 1.dp, border)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 12.dp)
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(16.dp)
                )
            }
            Column(
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Text(
                    text = stringResource(titleRes),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = ".${format.extension}",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
            }
        }
    }
}

private data class FormatTileMeta(
    val titleRes: Int,
    val icon: ImageVector,
    val accent: Color
)

private fun formatTileMeta(format: TargetFormat): FormatTileMeta {
    return when (format) {
        TargetFormat.PDF -> FormatTileMeta(R.string.fmt_pdf_title, Icons.Filled.PictureAsPdf, FormatAccents.Pdf)
        TargetFormat.DOCX -> FormatTileMeta(R.string.fmt_docx_title, Icons.Filled.Description, FormatAccents.Word)
        TargetFormat.XLSX -> FormatTileMeta(R.string.fmt_xlsx_title, Icons.Filled.TableChart, FormatAccents.Excel)
        TargetFormat.PPTX -> FormatTileMeta(R.string.fmt_pptx_title, Icons.Filled.Slideshow, FormatAccents.PowerPoint)
        TargetFormat.JPG -> FormatTileMeta(R.string.fmt_jpg_title, Icons.Filled.Image, FormatAccents.Image)
        TargetFormat.PNG -> FormatTileMeta(R.string.fmt_png_title, Icons.Filled.Image, FormatAccents.MergeSplit)
        TargetFormat.WEBP -> FormatTileMeta(R.string.fmt_webp_title, Icons.Filled.Image, FormatAccents.Archive)
        TargetFormat.TXT -> FormatTileMeta(R.string.fmt_txt_title, Icons.AutoMirrored.Filled.TextSnippet, FormatAccents.Word)
        TargetFormat.CSV -> FormatTileMeta(R.string.fmt_csv_title, Icons.Filled.GridOn, FormatAccents.Excel)
    }
}
