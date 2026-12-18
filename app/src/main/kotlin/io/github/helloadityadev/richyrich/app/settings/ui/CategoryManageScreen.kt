package io.github.helloadityadev.richyrich.app.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.book.BookService
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing

/**
 * S-013 — category management (Settings → More): calm income/expense
 * grouping, subcategories indented, archived section, create/rename/
 * archive/restore/merge with repository-validated plain-language errors,
 * accessible up/down reorder (no gestures). The journal is never touched:
 * rename/archive/merge preserve all history (ADR-0004).
 */
@Composable
fun CategoryManageScreen(
    bookViewModel: BookViewModel,
    modifier: Modifier = Modifier,
) {
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var createType by rememberSaveable { mutableStateOf("expense") }
    var renameTarget by rememberSaveable { mutableStateOf<BookService.AccountView?>(null) }
    var mergeTarget by rememberSaveable { mutableStateOf<BookService.AccountView?>(null) }

    val bookState by bookViewModel.state.collectAsState()
    val all = bookViewModel.allCategoriesManaged()
    val totals = bookViewModel.categoryTotals("expense") + bookViewModel.categoryTotals("income")

    Column(
        modifier = modifier.fillMaxWidth().padding(RRSpacing.Lg),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
    ) {
        Text(
            stringResource(R.string.categories_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            stringResource(R.string.categories_lede),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        listOf(
            "expense" to R.string.categories_expense_section,
            "income" to R.string.categories_income_section,
        ).forEach { (type, labelRes) ->
            val roots = all.filter { it.type == type && it.parentId == null }
            val archived = all.filter { it.type == type && it.archived }
            Text(
                stringResource(labelRes),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            roots.sortedWith(compareBy({ it.archived }, { it.name })).forEach { root ->
                CategoryRow(
                    view = root,
                    indent = false,
                    totalMinor = totals[root.id],
                    onRename = { renameTarget = root },
                    onArchive = { bookViewModel.archiveCategory(root.id) },
                    onUnarchive = { bookViewModel.unarchiveCategory(root.id) },
                    onMerge = { mergeTarget = root },
                    onMoveUp = { moveCategory(bookViewModel, roots, root, -1) },
                    onMoveDown = { moveCategory(bookViewModel, roots, root, +1) },
                )
                bookViewModel.categoryChildren(root.id).sortedBy { it.name }.forEach { child ->
                    CategoryRow(
                        view = child,
                        indent = true,
                        totalMinor = totals[child.id],
                        onRename = { renameTarget = child },
                        onArchive = { bookViewModel.archiveCategory(child.id) },
                        onUnarchive = { bookViewModel.unarchiveCategory(child.id) },
                        onMerge = null,
                        onMoveUp = null,
                        onMoveDown = null,
                    )
                }
            }
            if (archived.isNotEmpty()) {
                Text(
                    stringResource(R.string.categories_archived_section),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                archived.filter { it.parentId == null }.forEach { a ->
                    CategoryRow(
                        view = a,
                        indent = false,
                        totalMinor = totals[a.id],
                        onRename = null,
                        onArchive = null,
                        onUnarchive = { bookViewModel.unarchiveCategory(a.id) },
                        onMerge = null,
                        onMoveUp = null,
                        onMoveDown = null,
                    )
                }
            }
            OutlinedButton(onClick = {
                createType = type
                showCreate = true
            }) {
                Text(stringResource(R.string.categories_add))
            }
        }

        bookState.lastError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (showCreate) {
        CreateCategoryDialog(
            type = createType,
            parentOptions = all.filter { it.type == createType && !it.archived && it.parentId == null },
            onDismiss = { showCreate = false },
            onCreate = { name, parentId ->
                bookViewModel.createCategory(name, createType, parentId)
                showCreate = false
            },
        )
    }
    renameTarget?.let { target ->
        TextPromptDialog(
            title = stringResource(R.string.categories_rename_title, target.name),
            initial = target.name,
            confirmLabel = stringResource(R.string.categories_rename_confirm),
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                bookViewModel.renameCategory(target.id, newName)
                renameTarget = null
            },
        )
    }
    mergeTarget?.let { source ->
        val candidates =
            all.filter {
                it.type == source.type && !it.archived && it.id != source.id &&
                    it.parentId == null
            }
        AlertDialog(
            onDismissRequest = { mergeTarget = null },
            confirmButton = {},
            title = { Text(stringResource(R.string.categories_merge_title, source.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Sm)) {
                    Text(
                        stringResource(R.string.categories_merge_lede),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    candidates.forEach { candidate ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(candidate.name)
                            TextButton(onClick = {
                                bookViewModel.mergeCategory(source.id, candidate.id)
                                mergeTarget = null
                            }) { Text(stringResource(R.string.categories_merge_into, candidate.name)) }
                        }
                    }
                    if (candidates.isEmpty()) {
                        Text(stringResource(R.string.categories_merge_no_targets))
                    }
                }
            },
        )
    }
}

private fun moveCategory(
    vm: BookViewModel,
    siblings: List<BookService.AccountView>,
    target: BookService.AccountView,
    delta: Int,
) {
    val ordered = siblings.sortedWith(compareBy({ it.archived }, { it.name }))
    val idx = ordered.indexOfFirst { it.id == target.id }
    val swapWith = idx + delta
    if (idx == -1 || swapWith < 0 || swapWith >= ordered.size) return
    // Assign explicit stable orders to the whole level — deterministic,
    // accessible (buttons, not gestures), and repository-validated.
    ordered.forEachIndexed { i, view ->
        val order =
            when (i) {
                idx -> swapWith.toLong()
                swapWith -> idx.toLong()
                else -> i.toLong()
            }
        vm.setCategoryOrder(view.id, order)
    }
}

@Composable
private fun CategoryRow(
    view: BookService.AccountView,
    indent: Boolean,
    totalMinor: Long?,
    onRename: (() -> Unit)?,
    onArchive: (() -> Unit)?,
    onUnarchive: (() -> Unit)?,
    onMerge: (() -> Unit)?,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
) {
    RRCard(
        modifier =
            if (indent) {
                Modifier.fillMaxWidth().padding(start = RRSpacing.Xl)
            } else {
                Modifier.fillMaxWidth()
            },
    ) {
        Column(
            modifier = Modifier.padding(RRSpacing.Md),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (view.archived) stringResource(R.string.categories_archived_suffix, view.name) else view.name,
                    style = MaterialTheme.typography.bodyLarge,
                )
                totalMinor?.let {
                    Text(
                        it.toString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Sm)) {
                onRename?.let { TextButton(onClick = it) { Text(stringResource(R.string.categories_action_rename)) } }
                onArchive?.let { TextButton(onClick = it) { Text(stringResource(R.string.categories_action_archive)) } }
                onUnarchive?.let {
                    TextButton(
                        onClick = it,
                    ) { Text(stringResource(R.string.categories_action_restore)) }
                }
                onMerge?.let { TextButton(onClick = it) { Text(stringResource(R.string.categories_action_merge)) } }
                onMoveUp?.let { TextButton(onClick = it) { Text(stringResource(R.string.categories_action_up)) } }
                onMoveDown?.let { TextButton(onClick = it) { Text(stringResource(R.string.categories_action_down)) } }
            }
        }
    }
}

@Composable
private fun CreateCategoryDialog(
    type: String,
    parentOptions: List<BookService.AccountView>,
    onDismiss: () -> Unit,
    onCreate: (String, Long?) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var parentId by rememberSaveable { mutableStateOf<Long?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { if (name.isNotBlank()) onCreate(name, parentId) }) {
                Text(stringResource(R.string.categories_create_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.categories_cancel)) } },
        title = { Text(stringResource(R.string.categories_create_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Md)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.categories_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.categories_parent_label),
                    style = MaterialTheme.typography.labelMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Sm)) {
                    TextButton(onClick = { parentId = null }) {
                        Text(
                            stringResource(R.string.categories_parent_none),
                            fontWeight = if (parentId == null) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                    parentOptions.take(4).forEach { option ->
                        TextButton(onClick = { parentId = option.id }) {
                            Text(
                                option.name,
                                fontWeight = if (parentId == option.id) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.categories_create_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun TextPromptDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { if (value.isNotBlank()) onConfirm(value) }) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.categories_cancel)) } },
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    )
}
