package org.jellyfin.androidtv.catalog

import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.DiffCallback
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.Row
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber

/**
 * The catalog's rows on the home screen, below Jellyfin's own: Downloads,
 * Picked for you, Because you watched…, classics you can watch now, trending.
 * Refreshing updates each row in place (by its key), so focus stays put.
 */
class CatalogHomeRows(private val rowsAdapter: MutableObjectAdapter<Row>) : KoinComponent {
	private val catalog by inject<CatalogApi>()
	private val userRepository by inject<UserRepository>()
	private val rows = linkedMapOf<String, ListRow>()

	/** Same title (and download): a card that stays put while its row updates. */
	object Diff : DiffCallback<CatalogSearchItem>() {
		override fun areItemsTheSame(oldItem: CatalogSearchItem, newItem: CatalogSearchItem) =
			oldItem.kind == newItem.kind && oldItem.tmdbId == newItem.tmdbId && oldItem.job?.id == newItem.job?.id &&
				// a library title Jellyfin could not match to TMDB: its item ID says which
				(oldItem.tmdbId != null || oldItem.library?.itemIds == newItem.library?.itemIds)

		override fun areContentsTheSame(oldItem: CatalogSearchItem, newItem: CatalogSearchItem) = oldItem == newItem
	}

	/** Fetch the rows and put them on screen. True while a download is running or waiting. */
	suspend fun refresh(): Boolean {
		val home = try {
			catalog.home(userRepository.currentUser.value?.id?.toString())
		} catch (err: CatalogException) {
			Timber.w("Catalog home rows: ${err.message}")
			return false
		}
		withContext(Dispatchers.Main) { show(home.rows.filter { it.items.isNotEmpty() }) }
		return home.rows.any { row -> row.items.any { it.job?.state in setOf("queued", "downloading", "cancelling") } }
	}

	private fun show(wanted: List<CatalogHomeRow>) {
		val keys = wanted.map { it.key }.toSet()
		for ((key, row) in rows.entries.toList()) if (key !in keys) {
			rowsAdapter.remove(row)
			rows.remove(key)
		}
		// New rows go just before the next row already shown, or at the end.
		for ((i, want) in wanted.withIndex()) {
			val existing = rows[want.key]
			if (existing != null) {
				(existing.adapter as ArrayObjectAdapter).setItems(want.items, Diff)
				continue
			}
			val items = ArrayObjectAdapter(CatalogCardPresenter()).apply { setItems(want.items, Diff) }
			val row = ListRow(HeaderItem(want.title), items)
			val next = wanted.drop(i + 1).firstNotNullOfOrNull { rows[it.key] }
			val at = next?.let { rowsAdapter.indexOf(it) }?.takeIf { it >= 0 } ?: rowsAdapter.size()
			rowsAdapter.add(at, row)
			rows[want.key] = row
		}
	}
}
