package io.legado.app.ui.book.txtreplace

import android.text.format.Formatter
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.ui.widget.components.AppPageTopBar
import io.legado.app.ui.widget.components.AppScaffold

/**
 * 本地 TXT 批量查找 / 替换页。
 *
 * 交互刻意分成「预览」与「保存并生效」两步：整文件替换会改变字符数，章节的字节偏移
 * 随之全部变化，一旦误改，目录与阅读位置都会错位，所以保存前必须让用户看到命中行号与原文。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TxtReplaceScreen(
    state: TxtReplaceUiState,
    onBack: () -> Unit,
    onFindChange: (String) -> Unit,
    onReplacementChange: (String) -> Unit,
    onToggleRegex: () -> Unit,
    onToggleIgnoreCase: () -> Unit,
    onToggleDotAll: () -> Unit,
    onPreview: () -> Unit,
    onSave: () -> Unit,
    onApplySuggestion: () -> Unit,
) {
    AppScaffold(
        topBar = {
            AppPageTopBar(
                title = stringResource(R.string.txt_replace),
                subtitle = state.fileName.ifBlank { null },
                onBackClick = onBack
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.txt_replace_backup_tip),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onSave,
                        enabled = state.canSave,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .height(48.dp)
                    ) {
                        if (state.saving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text(stringResource(R.string.txt_replace_save))
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
        ) {
            if (state.loading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(modifier = Modifier.padding(bottom = 12.dp))
                        Text(
                            text = stringResource(R.string.txt_replace_loading),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                return@Column
            }
            if (state.loadError != null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.txt_replace_load_failed, state.loadError),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                return@Column
            }

            val context = LocalContext.current
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(
                    text = stringResource(
                        R.string.txt_replace_file_info,
                        state.charsetName,
                        Formatter.formatShortFileSize(context, state.sizeBytes)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = state.filePath,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Text(
                text = stringResource(R.string.txt_replace_source_tip),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)
            )

            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                OutlinedTextField(
                    value = state.find,
                    onValueChange = onFindChange,
                    label = { Text(stringResource(R.string.txt_replace_find)) },
                    placeholder = { Text(stringResource(R.string.txt_replace_find_hint)) },
                    singleLine = false,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                )
                OutlinedTextField(
                    value = state.replacement,
                    onValueChange = onReplacementChange,
                    label = { Text(stringResource(R.string.txt_replace_replacement)) },
                    placeholder = { Text(stringResource(R.string.txt_replace_replacement_hint)) },
                    singleLine = false,
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = state.regex,
                        onClick = onToggleRegex,
                        label = { Text(stringResource(R.string.txt_replace_regex)) }
                    )
                    FilterChip(
                        selected = state.ignoreCase,
                        onClick = onToggleIgnoreCase,
                        label = { Text(stringResource(R.string.txt_replace_ignore_case)) }
                    )
                    FilterChip(
                        selected = state.dotAll,
                        onClick = onToggleDotAll,
                        label = { Text(stringResource(R.string.txt_replace_dot_all)) }
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onPreview,
                        enabled = state.canPreview,
                        modifier = Modifier.height(44.dp)
                    ) {
                        if (state.previewing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text(stringResource(R.string.txt_replace_preview))
                        }
                    }
                    Text(
                        text = state.previewError
                            ?: state.preview?.let { stringResource(R.string.txt_replace_total, it.total) }
                                .orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.previewError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .weight(1f)
                    )
                }
                if (state.hint != null) {
                    Text(
                        text = state.hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    if (state.suggestion != null) {
                        TextButton(onClick = onApplySuggestion) {
                            Text(stringResource(R.string.txt_replace_try_suggestion))
                        }
                    }
                }
                if (state.savedCount != null) {
                    Text(
                        text = stringResource(R.string.txt_replace_saved, state.savedCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            val preview = state.preview
            if (preview != null && preview.hits.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.txt_replace_truncated,
                        preview.total,
                        preview.hits.size
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)
                )
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(preview.hits) { hit ->
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text(
                                text = stringResource(R.string.txt_replace_line, hit.line),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = hit.original,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.txt_replace_arrow, hit.replaced),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
