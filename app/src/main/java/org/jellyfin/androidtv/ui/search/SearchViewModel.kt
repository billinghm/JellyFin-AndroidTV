package org.jellyfin.androidtv.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.catalog.CatalogApi
import org.jellyfin.androidtv.catalog.CatalogException
import org.jellyfin.androidtv.catalog.CatalogGroup
import org.jellyfin.androidtv.catalog.RecentSearches
import org.jellyfin.sdk.model.api.BaseItemKind
import timber.log.Timber
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class SearchViewModel(
	private val searchRepository: SearchRepository,
	private val catalogApi: CatalogApi,
	private val userRepository: UserRepository,
	private val recentSearches: RecentSearches,
) : ViewModel() {
	companion object {
		// Short: results follow each letter typed, like a streaming service's search.
		private val debounceDuration = 250.milliseconds

		// Home rows shown while the search box is empty.
		private val suggestionRows = listOf("picks", "trending-movie", "trending-tv")

		private val groups = mapOf(
			R.string.lbl_movies to setOf(BaseItemKind.MOVIE),
			R.string.lbl_series to setOf(BaseItemKind.SERIES),
			R.string.lbl_episodes to setOf(BaseItemKind.EPISODE),
			R.string.lbl_videos to setOf(BaseItemKind.VIDEO),
			R.string.lbl_programs to setOf(BaseItemKind.LIVE_TV_PROGRAM),
			R.string.channels to setOf(BaseItemKind.LIVE_TV_CHANNEL),
			R.string.lbl_playlists to setOf(BaseItemKind.PLAYLIST),
			R.string.lbl_artists to setOf(BaseItemKind.MUSIC_ARTIST),
			R.string.lbl_albums to setOf(BaseItemKind.MUSIC_ALBUM),
			R.string.lbl_songs to setOf(BaseItemKind.AUDIO),
			R.string.photo_albums to setOf(BaseItemKind.PHOTO_ALBUM),
			R.string.photos to setOf(BaseItemKind.PHOTO),
			R.string.lbl_collections to setOf(BaseItemKind.BOX_SET),
			R.string.lbl_people to setOf(BaseItemKind.PERSON),
		)
	}

	private var searchJob: Job? = null

	private var previousQuery: String? = null

	private var suggestions: List<CatalogGroup>? = null

	private val _searchResultsFlow = MutableStateFlow<Collection<SearchResultGroup>>(emptyList())
	val searchResultsFlow = _searchResultsFlow.asStateFlow()

	// From the catalog service: titles not in the library ("Available to stream or
	// download", "No source yet"), or suggestions while nothing is typed.
	private val _catalogResultsFlow = MutableStateFlow<List<CatalogGroup>>(emptyList())
	val catalogResultsFlow = _catalogResultsFlow.asStateFlow()

	fun searchImmediately(query: String) = searchDebounced(query, 0.milliseconds)

	/**
	 * Each letter updates the results: what is on screen stays until the new
	 * results are in, and the catalog's rows appear as soon as they arrive,
	 * without waiting for the library's.
	 */
	fun searchDebounced(query: String, debounce: Duration = debounceDuration): Boolean {
		val trimmed = query.trim()
		if (trimmed == previousQuery) return false
		previousQuery = trimmed

		searchJob?.cancel()

		if (trimmed.isBlank()) {
			_searchResultsFlow.value = emptyList()
			showSuggestions()
			return true
		}

		searchJob = viewModelScope.launch {
			delay(debounce)

			launch {
				try {
					_catalogResultsFlow.value = catalogApi.search(trimmed).groups
						.filter { it.key != "library" && it.items.isNotEmpty() }
						.sortedBy { it.key != "available" } // what can be watched first, films and shows
				} catch (err: CatalogException) {
					Timber.w(err, "Catalog search failed")
				}
			}

			_searchResultsFlow.value = groups.map { (stringRes, itemKinds) ->
				async {
					val result = searchRepository.search(trimmed, itemKinds)
					val items = result.getOrNull().orEmpty()

					SearchResultGroup(stringRes, items)
				}
			}.awaitAll()
		}

		return true
	}

	/** Back on the search screen: what was opened from it since is in Recently searched. */
	fun onShown() {
		if (previousQuery.isNullOrBlank()) showSuggestions()
	}

	/** Recently searched, then Picked for you and trending (the home rows), while the box is empty. */
	private fun showSuggestions() {
		suggestions?.let {
			_catalogResultsFlow.value = recent() + it
			return
		}
		_catalogResultsFlow.value = recent()
		searchJob = viewModelScope.launch {
			try {
				val home = catalogApi.home(userRepository.currentUser.value?.id?.toString())
				val rows = suggestionRows.mapNotNull { key -> home.rows.firstOrNull { it.key == key } }
					.filter { it.items.isNotEmpty() }
					.map { CatalogGroup("suggest-${it.key}", it.title, it.items, it.kind) }
				suggestions = rows
				if (previousQuery.isNullOrBlank()) _catalogResultsFlow.value = recent() + rows
			} catch (err: CatalogException) {
				Timber.w(err, "Catalog suggestions failed")
			}
		}
	}

	private fun recent(): List<CatalogGroup> = recentSearches.items()
		.takeIf { it.isNotEmpty() }
		?.let { listOf(CatalogGroup("recent", "Recently searched", it, "mixed")) }
		.orEmpty()
}
