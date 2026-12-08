package org.jellyfin.androidtv.catalog

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import timber.log.Timber

/**
 * Films and shows opened from search, newest first: the "Recently searched" row
 * while the search box is empty. Kept on the TV, at most [MAX].
 */
class RecentSearches(context: Context, private val api: ApiClient) {
	companion object {
		private const val MAX = 20
		private const val KEY = "items"
	}

	private val prefs = context.getSharedPreferences("catalog_recent_searches", Context.MODE_PRIVATE)
	private val json = Json { ignoreUnknownKeys = true }
	private val serializer = ListSerializer(CatalogSearchItem.serializer())

	fun items(): List<CatalogSearchItem> = try {
		prefs.getString(KEY, null)?.let { json.decodeFromString(serializer, it) }.orEmpty()
	} catch (err: IllegalArgumentException) { // an older or broken list: start again
		Timber.w(err, "Recent searches unreadable")
		emptyList()
	}

	/** A title from the catalog's search. */
	fun add(item: CatalogSearchItem) {
		// What it was then, without what goes stale (a download's state, a pick's reason).
		val kept = item.copy(job = null, note = null, reason = null)
		val list = listOf(kept) + items().filterNot { it.sameAs(kept) }
		prefs.edit { putString(KEY, json.encodeToString(serializer, list.take(MAX))) }
	}

	/** A film or show from the library's own search rows. */
	fun add(item: BaseItemDto) {
		val kind = when (item.type) {
			BaseItemKind.MOVIE -> "movie"
			BaseItemKind.SERIES -> "tv"
			else -> return // episodes, people, music…: not what this row is for
		}
		add(CatalogSearchItem(
			tmdbId = item.providerIds?.entries?.firstOrNull { it.key.equals("Tmdb", ignoreCase = true) }
				?.value?.toIntOrNull(),
			title = item.name ?: return,
			year = item.productionYear,
			overview = item.overview,
			poster = api.imageApi.getItemImageUrl(itemId = item.id, imageType = ImageType.PRIMARY, maxHeight = 480),
			library = CatalogLibrary(itemIds = listOf(item.id.toString().replace("-", ""))),
			kind = kind,
		))
	}

	private fun CatalogSearchItem.sameAs(other: CatalogSearchItem): Boolean {
		if (tmdbId != null && tmdbId == other.tmdbId && kind == other.kind) return true
		val id = library?.itemIds?.firstOrNull()
		return id != null && id == other.library?.itemIds?.firstOrNull()
	}
}
