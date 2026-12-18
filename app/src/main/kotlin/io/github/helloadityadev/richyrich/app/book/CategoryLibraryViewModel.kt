package io.github.helloadityadev.richyrich.app.book

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helloadityadev.richyrich.core.database.Account
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * S-013 — the category/tag/payee LIBRARY surface (D-012: categories are
 * chart-of-accounts accounts), deliberately separate from journaling:
 * pickers, management screens and metadata lenses read here; the journal
 * lives in BookViewModel/BookService. Nothing here can move money — the
 * only write paths are repository-validated metadata operations
 * (ADR-0004), and the entry sheet still saves through BookService.
 */
@HiltViewModel
class CategoryLibraryViewModel
    @Inject
    constructor(
        private val repo: JournalRepository,
    ) : ViewModel() {
        data class CategoryView(
            val id: Long,
            val name: String,
            val type: String,
            val parentId: Long?,
            val archived: Boolean,
        )

        data class LibraryState(
            val lastAction: String? = null,
            val lastError: String? = null,
        )

        private val _state = MutableStateFlow(LibraryState())

        val state: StateFlow<LibraryState> = _state

        /** All income/expense categories incl. archived (management list). */
        fun allCategoriesManaged(): List<CategoryView> =
            (
                repo.categoriesByType("expense", includeArchived = true) +
                    repo.categoriesByType("income", includeArchived = true)
            ).map { it.toView() }

        /** Active, fold-excluded categories for entry pickers (type-aware). */
        fun categoryAccountsForEntry(type: TxnType?): List<CategoryView> =
            allCategoriesManaged().filter {
                !it.archived &&
                    (type == null || it.type == type.name.lowercase()) &&
                    repo.categoryFoldTarget(it.id) == null
            }

        /** Active categories of one flow type (management + picker source). */
        fun activeCategories(type: String): List<CategoryView> =
            allCategoriesManaged().filter { it.type == type && !it.archived }

        /** Children of a category (subcategories, ≤ 2 levels total). */
        fun categoryChildren(parentId: Long): List<CategoryView> =
            allCategoriesManaged().filter { it.parentId == parentId }

        /** Recent-first category names for the entry picker (per flow type). */
        fun recentCategoryNames(type: String): List<String> =
            repo.recentCategoryIds(type).mapNotNull { id -> repo.accountById(id)?.name }

        /** Fold-aware per-category totals for management/reporting. */
        fun categoryTotals(type: String): Map<Long, Long> = repo.categoryTotals(type)

        fun tagsForTxn(txnId: Long): List<String> = repo.tagsForTxn(txnId).map { it.name }

        fun allTags(): List<String> = repo.allTags().map { it.name }

        fun payeeForTxn(txnId: Long): String? = repo.payeeNameForTxn(txnId)

        fun allPayees(): List<String> = repo.allPayees().map { it.name }

        // -- management actions (repository-validated, plain-language) ------

        fun createCategory(
            name: String,
            type: String,
            parentId: Long?,
        ) {
            guard("Category created") {
                repo.createCategory(name, type, parentId, currentBaseCurrency())
            }
        }

        fun renameCategory(
            id: Long,
            newName: String,
        ) {
            guard("Category renamed") { repo.renameCategory(id, newName) }
        }

        fun archiveCategory(id: Long) {
            guard("Category archived") { repo.archiveCategory(id) }
        }

        fun unarchiveCategory(id: Long) {
            guard("Category restored") { repo.unarchiveCategory(id) }
        }

        fun setCategoryOrder(
            id: Long,
            sortOrder: Long,
        ) {
            guard(null) { repo.setCategorySortOrder(id, sortOrder) }
        }

        fun mergeCategory(
            sourceId: Long,
            targetId: Long,
        ) {
            guard("Categories merged") { repo.mergeCategory(sourceId, targetId) }
        }

        fun addTagsToTxn(
            txnId: Long,
            names: List<String>,
        ) {
            guard("Tags updated") { repo.addTagsToTxn(txnId, names) }
        }

        fun removeTagFromTxn(
            txnId: Long,
            tagName: String,
        ) {
            val tag = repo.allTags().firstOrNull { it.name == tagName } ?: return
            guard("Tag removed") { repo.removeTagFromTxn(txnId, tag.id) }
        }

        private fun guard(
            successMessage: String?,
            block: () -> Unit,
        ) {
            try {
                block()
                if (successMessage != null) {
                    _state.value = _state.value.copy(lastAction = successMessage, lastError = null)
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(lastError = e.message ?: "The change could not be saved")
            }
        }

        /** The entry sheet saves asynchronously after post; keep errors fresh. */
        fun clearMessages() {
            _state.value = _state.value.copy(lastAction = null, lastError = null)
        }

        // -- internals -------------------------------------------------------

        private fun Account.toView() =
            CategoryView(
                id = id,
                name = name,
                type = type,
                parentId = parent_id,
                archived = archived_at != null,
            )

        private fun currentBaseCurrency(): String = repo.setting("book.base_currency") ?: "INR"

        /** Kept for future async surfaces; today all reads are synchronous. */
        fun refreshAsync() {
            viewModelScope.launch { allCategoriesManaged() }
        }
    }
