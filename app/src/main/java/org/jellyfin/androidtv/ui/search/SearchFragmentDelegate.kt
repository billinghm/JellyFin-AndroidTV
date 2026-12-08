package org.jellyfin.androidtv.ui.search

import android.content.Context
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.OnItemViewClickedListener
import androidx.leanback.widget.OnItemViewSelectedListener
import androidx.leanback.widget.Row
import org.jellyfin.androidtv.catalog.CatalogActions
import org.jellyfin.androidtv.catalog.CatalogCardPresenter
import org.jellyfin.androidtv.catalog.CatalogGroup
import org.jellyfin.androidtv.catalog.CatalogHomeRows
import org.jellyfin.androidtv.catalog.CatalogSearchItem
import org.jellyfin.androidtv.catalog.RecentSearches
import org.jellyfin.androidtv.constant.QueryType
import org.jellyfin.androidtv.data.service.BackgroundService
import org.jellyfin.androidtv.ui.itemhandling.BaseRowItem
import org.jellyfin.androidtv.ui.itemhandling.ItemLauncher
import org.jellyfin.androidtv.ui.itemhandling.ItemRowAdapter
import org.jellyfin.androidtv.ui.presentation.CardPresenter
import org.jellyfin.androidtv.ui.presentation.CustomListRowPresenter
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter

class SearchFragmentDelegate(
	private val context: Context,
	private val backgroundService: BackgroundService,
	private val itemLauncher: ItemLauncher,
	private val recentSearches: RecentSearches,
) {
	val rowsAdapter = MutableObjectAdapter<Row>(CustomListRowPresenter())

	// The library's rows come first, then the catalog's; each set is replaced on
	// its own, so one arriving never wipes the other.
	private val libraryRows = mutableListOf<Row>()
	private val catalogRows = linkedMapOf<String, ListRow>()

	fun showResults(searchResultGroups: Collection<SearchResultGroup>) {
		libraryRows.forEach { rowsAdapter.remove(it) }
		libraryRows.clear()
		for ((labelRes, baseItems) in searchResultGroups) {
			if (baseItems.isEmpty()) continue
			// No parent: the row is placed here, above the catalog's rows.
			val adapter = ItemRowAdapter(context, baseItems.toList(), CardPresenter(), null, QueryType.Search)
			val row = ListRow(HeaderItem(context.getString(labelRes)), adapter)
			adapter.setRow(row)
			adapter.Retrieve()
			if (adapter.size() == 0) continue
			rowsAdapter.add(libraryRows.size, row)
			libraryRows.add(row)
		}
	}

	/**
	 * Titles from the catalog (or suggestions while nothing is typed), below the
	 * library's rows. A row that stays updates in place: cards for titles still
	 * matching stay put, new ones slide in, the rest go.
	 */
	fun showCatalog(groups: List<CatalogGroup>) {
		val wanted = groups.associateBy { "${it.kind}:${it.key}" }
		for ((key, row) in catalogRows.entries.toList()) if (key !in wanted) {
			rowsAdapter.remove(row)
			catalogRows.remove(key)
		}
		for ((i, entry) in wanted.entries.withIndex()) {
			val (key, group) = entry
			val row = catalogRows.getOrPut(key) {
				ListRow(HeaderItem(group.title), ArrayObjectAdapter(CatalogCardPresenter()))
			}
			(row.adapter as ArrayObjectAdapter).setItems(group.items, CatalogHomeRows.Diff)
			val at = libraryRows.size + i
			val now = rowsAdapter.indexOf(row)
			if (now != at) {
				if (now >= 0) rowsAdapter.remove(row)
				rowsAdapter.add(minOf(at, rowsAdapter.size()), row)
			}
		}
		// Keep the map in screen order for the next update.
		val ordered = wanted.keys.mapNotNull { k -> catalogRows[k]?.let { k to it } }
		catalogRows.clear()
		catalogRows.putAll(ordered)
	}

	val onItemViewClickedListener = OnItemViewClickedListener { _, item, _, row ->
		if (item is CatalogSearchItem) {
			recentSearches.add(item)
			// A recent title may be in the library: open it there, else offer Stream or Download.
			CatalogActions.openHomeItem(context, item)
			return@OnItemViewClickedListener
		}
		if (item !is BaseRowItem) return@OnItemViewClickedListener
		item.baseItem?.let(recentSearches::add)
		row as ListRow
		val adapter = row.adapter as ItemRowAdapter
		itemLauncher.launch(item as BaseRowItem?, adapter, context)
	}

	val onItemViewSelectedListener = OnItemViewSelectedListener { _, item, _, _ ->
		val baseItem = (item as? BaseRowItem)?.baseItem
		if (baseItem != null) {
			backgroundService.setBackground(baseItem)
		} else {
			backgroundService.clearBackgrounds()
		}
	}
}
