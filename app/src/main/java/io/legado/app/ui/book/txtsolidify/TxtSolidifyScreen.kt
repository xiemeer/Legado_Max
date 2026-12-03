package io.legado.app.ui.book.txtsolidify

import android.text.format.Formatter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.ui.widget.components.AppPageTopBar
import io.legado.app.ui.widget.components.AppScaffold

/**
 * 固化确认页。
 *
 * 这是写回原文件的不可逆操作（只靠备份兜底），所以把统计、警告、开关都放在 committing
 * 按钮上方，用户必须看完再点；执行结果保留在页面里，不因 toast 消失而看不到备份路径。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TxtSolidifyScreen(
    state: TxtSolidifyUiState,
    onBack: () -> Unit,
    onToggleChineseConvert: () -> Unit,
    onToggleReSegment: () -> Unit,
    onCommit: () -> Unit,
) {
    AppScaffold(
        topBar = {
            AppPageTopBar(
                title = stringResource(R.string.txt_solidify),
                subtitle = state.preview?.bookName,
                onBackClick = onBack,
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.txt_solidify_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Button(
                        onClick = onCommit,
                        enabled = state.canCommit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .height(48.dp),
                    ) {
                        if (state.committing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text(stringResource(R.string.txt_solidify_commit))
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            when {
                state.loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(modifier = Modifier.padding(bottom = 12.dp))
                            Text(
                                text = stringResource(R.string.txt_solidify_loading),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                state.loadError != null -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(R.string.txt_solidify_load_failed, state.loadError),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                state.preview != null -> {
                    val context = LocalContext.current
                    val preview = state.preview
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(
                            text = stringResource(
                                R.string.txt_solidify_info,
                                preview.chapterCount,
                                preview.volumeCount,
                                preview.editedCount,
                                Formatter.formatShortFileSize(context, preview.estimatedBytes),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(R.string.txt_solidify_replace_follow),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Text(
                            text = if (state.useReplace) {
                                stringResource(R.string.txt_solidify_rules, preview.ruleCount)
                            } else {
                                stringResource(R.string.txt_solidify_replace_off)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Text(
                            text = preview.filePath,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                        val tips = mutableListOf<String>()
                        tips.add(stringResource(R.string.txt_solidify_tip_backup))
                        if (preview.editedCount > 0) {
                            tips.add(stringResource(R.string.txt_solidify_tip_edited, preview.editedCount))
                        }
                        tips.add(stringResource(R.string.txt_solidify_tip_titles))
                        if (state.useReplace && preview.ruleCount > 0) {
                            tips.add(stringResource(R.string.txt_solidify_tip_rules, preview.ruleCount))
                        }
                        if (state.reSegment) {
                            tips.add(stringResource(R.string.txt_solidify_tip_resegment))
                        }
                        tips.forEach { tip ->
                            Text(
                                text = "· $tip",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                        FilterChip(
                            selected = state.chineseConvert,
                            onClick = onToggleChineseConvert,
                            label = { Text(stringResource(R.string.txt_solidify_convert)) },
                        )
                        FilterChip(
                            selected = state.reSegment,
                            onClick = onToggleReSegment,
                            label = { Text(stringResource(R.string.txt_solidify_resegment)) },
                        )
                        Text(
                            text = stringResource(R.string.txt_solidify_irreversible_tip),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        state.result?.let { result ->
                            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                            Text(
                                text = if (result.ok) {
                                    stringResource(
                                        R.string.txt_solidify_done,
                                        result.newChapterCount,
                                        result.matchedBookmarks,
                                    )
                                } else {
                                    stringResource(R.string.txt_solidify_failed, result.message)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (result.ok) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                            )
                            result.backupPath?.let { path ->
                                Text(
                                    text = stringResource(R.string.txt_solidify_backup, path),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
