package org.jellyfin.androidtv.catalog

import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.androidtv.util.getActivity
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.serializer.toUUID
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.Locale

/**
 * The Stream and Download actions: check which sites have the film, let the
 * viewer pick a source and quality (the best one first), then either play it or
 * have the server download it into the library.
 */
object CatalogActions : KoinComponent {
	private val catalog by inject<CatalogApi>()
	private val playbackHelper by inject<PlaybackHelper>()
	private val navigation by inject<NavigationRepository>()
	private val api by inject<ApiClient>()

	enum class Mode { STREAM, DOWNLOAD }

	/** The film's TMDB ID, if it is a movie Jellyfin has identified. */
	@JvmStatic
	fun tmdbIdOf(item: BaseItemDto?): Int? {
		if (item?.type != BaseItemKind.MOVIE) return null
		return item.providerIds?.entries
			?.firstOrNull { it.key.equals("Tmdb", ignoreCase = true) }
			?.value?.toIntOrNull()
	}

	@JvmStatic
	fun stream(context: Context, tmdbId: Int) = choose(context, tmdbId, Mode.STREAM)

	@JvmStatic
	fun download(context: Context, tmdbId: Int) = choose(context, tmdbId, Mode.DOWNLOAD)

	/** A film or show found in search (or a home row) but not in the library yet: its details page. */
	fun showSearchResult(context: Context, item: CatalogSearchItem) {
		if (item.tmdbId == null) return
		navigation.navigate(Destinations.catalogDetails(item))
	}

	/** The short version of the details page: the overview, and Stream or Download. */
	fun showSearchResultDialog(context: Context, item: CatalogSearchItem) {
		val tmdbId = item.tmdbId ?: return
		if (item.isShow) {
			showShow(context, item)
			return
		}
		val where = when {
			item.sources.isNotEmpty() -> "Found on " + item.sources.joinToString(", ") { it.label } + "."
			else -> "No source known yet. Stream or Download will check the sites now."
		}
		AlertDialog.Builder(context)
			.setTitle(item.display)
			.setMessage(listOfNotNull(item.reason?.let { "Picked for you: $it" },
				item.overview?.takeIf { it.isNotBlank() }, where).joinToString("\n\n"))
			.setPositiveButton("Stream") { _, _ -> stream(context, tmdbId) }
			.setNeutralButton("Download") { _, _ -> download(context, tmdbId) }
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	/**
	 * A show found in search. Add to library puts every available episode in as a
	 * stream and opens the show's own page, where seasons and episodes browse and
	 * play like any show; Download episodes picks a season, then episodes.
	 */
	private fun showShow(context: Context, item: CatalogSearchItem) {
		val tmdbId = item.tmdbId ?: return
		val count = item.episodes?.takeIf { it.total > 0 }?.let { "${it.available} of ${it.total} episodes available" }
		val where = when {
			item.library != null -> "In your library."
			item.sources.isNotEmpty() -> listOfNotNull(count, "Found on " + item.sources.joinToString(", ") { it.label } + ".").joinToString(". ")
			item.episodes != null -> "No site has any episodes of this show yet."
			else -> "Not checked yet. Add to library checks the sites now."
		}
		AlertDialog.Builder(context)
			.setTitle(item.display)
			.setMessage(listOfNotNull(item.reason?.let { "Picked for you: $it" },
				item.overview?.takeIf { it.isNotBlank() }, where).joinToString("\n\n"))
			.setPositiveButton("Add to library") { _, _ -> addShow(context, tmdbId, reopen = false) }
			.setNeutralButton("Download episodes") { _, _ -> downloadEpisodes(context, tmdbId) }
			.setNegativeButton("Pick one episode") { _, _ -> episodes(context, tmdbId) }
			.show()
	}

	/**
	 * Every available episode into the library as a stream, then the show's page.
	 * [reopen]: already on that page, so replace it (the new episodes appear).
	 */
	@JvmStatic
	fun addShow(context: Context, tmdbId: Int, reopen: Boolean) {
		var job: Job? = null
		val wait = busy(context, "Adding every available episode to your library…\n" +
			"The first check of a show can take a minute.") { job }
		job = scope(context).launch {
			try {
				val result = catalog.addShow(tmdbId)
				wait.dismiss()
				toast(context, when (result.added) {
					0 -> "${result.title}: all ${result.inLibrary} available episodes are already in your library."
					else -> "${result.title}: added ${result.added} episodes (${result.inLibrary} in your library)."
				})
				navigation.navigate(Destinations.itemDetails(result.itemId.toUUID()), reopen)
			} catch (err: CancellationException) {
				throw err
			} catch (err: CatalogException) {
				wait.dismiss()
				toast(context, err.message)
			}
		}
	}

	/** Show -> season -> tick episodes (or the whole season) -> the server downloads them. */
	@JvmStatic
	fun downloadEpisodes(context: Context, tmdbId: Int) {
		var job: Job? = null
		val wait = busy(context, "Checking which episodes are available…\n" +
			"The first check of a show can take a minute.") { job }
		job = scope(context).launch {
			val show = try {
				catalog.show(tmdbId)
			} catch (err: CancellationException) {
				throw err
			} catch (err: CatalogException) {
				wait.dismiss()
				toast(context, err.message)
				return@launch
			}
			wait.dismiss()
			pickDownloadSeason(context, tmdbId, show)
		}
	}

	private fun pickDownloadSeason(context: Context, tmdbId: Int, show: CatalogShow) {
		val seasons = show.seasons.filter { s -> s.episodes.any { it.downloadable } }
		val builder = AlertDialog.Builder(context)
			.setTitle("Download · ${show.show.display}")
			.setNegativeButton(android.R.string.cancel, null)
		if (seasons.isEmpty()) {
			builder.setMessage("No site has a downloadable copy of any episode yet.").show()
			return
		}
		builder.setItems(seasons.map { s ->
			val can = s.episodes.count { it.downloadable }
			val done = s.episodes.count { it.library == "downloaded" }
			val busy = s.episodes.count { it.downloading }
			listOfNotNull("Season ${s.season} · $can of ${s.episodes.size} episodes",
				"$done downloaded".takeIf { done > 0 }, "$busy downloading".takeIf { busy > 0 }).joinToString(" · ")
		}.toTypedArray()) { _, which -> pickDownloadEpisodes(context, tmdbId, show, seasons[which]) }.show()
	}

	private fun pickDownloadEpisodes(context: Context, tmdbId: Int, show: CatalogShow, season: CatalogSeason) {
		val episodes = season.episodes.filter { it.downloadable }
		val checked = BooleanArray(episodes.size)
		val labels = episodes.map { e ->
			val state = when {
				e.library == "downloaded" -> "✓ downloaded"
				e.download?.state == "downloading" -> "downloading ${e.download.percent?.toInt() ?: 0}%"
				e.download?.state == "queued" -> "queued"
				else -> e.downloadBytes?.let { size(it) }
			}
			listOfNotNull("${e.episode}. ${e.title.ifBlank { e.code }}", state).joinToString(" · ")
		}
		val todo = episodes.filter { it.library != "downloaded" && !it.downloading }
		AlertDialog.Builder(context)
			.setTitle("${show.show.title} · Season ${season.season}")
			.setMultiChoiceItems(labels.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
			.setPositiveButton("Download ticked") { _, _ ->
				val picked = episodes.filterIndexed { i, _ -> checked[i] }
				if (picked.isEmpty()) toast(context, "Tick the episodes to download first.")
				else confirmDownload(context, tmdbId, show, picked, wholeSeason = null)
			}
			.setNeutralButton("Whole season") { _, _ ->
				if (todo.isEmpty()) toast(context, "Every episode of season ${season.season} is downloaded or on its way.")
				else confirmDownload(context, tmdbId, show, todo, wholeSeason = season.season)
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun confirmDownload(context: Context, tmdbId: Int, show: CatalogShow, picked: List<CatalogShowEpisode>, wholeSeason: Int?) {
		val bytes = picked.filter { it.library != "downloaded" }.sumOf { it.downloadBytes ?: 0 }
		val what = if (wholeSeason != null) "season $wholeSeason (${picked.size} episodes)"
		else if (picked.size == 1) picked[0].code else "${picked.size} episodes"
		AlertDialog.Builder(context)
			.setTitle("Download ${show.show.title} $what?")
			.setMessage("About ${size(bytes)} on the server. Episodes download one at a time and " +
				"appear in your library as each one finishes.")
			.setPositiveButton("Download") { _, _ ->
				scope(context).launch {
					try {
						val batch = if (wholeSeason != null) catalog.downloadSeason(tmdbId, wholeSeason)
						else catalog.downloadEpisodes(tmdbId, picked.map { it.season to it.episode })
						val skipped = batch.skipped.groupBy { it.why }.entries.joinToString("; ") { (why, l) -> "${l.size} $why" }
						toast(context, "Downloading ${batch.jobs.size} episodes (${size(batch.totalBytes)})." +
							if (skipped.isNotEmpty()) " Skipped: $skipped." else "")
					} catch (err: CatalogException) {
						toast(context, err.message)
					}
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	/** On an episode's own page: download this episode (the best copy). */
	@JvmStatic
	fun downloadThisEpisode(context: Context, item: BaseItemDto) = withEpisode(context, item) { tmdbId, s, e ->
		try {
			val job = catalog.downloadEpisode(tmdbId, s, e)
			if (job.state == "done") toast(context, "Already downloaded.")
			else offerWatch(context, job)
		} catch (err: CatalogException) {
			toast(context, err.message)
		}
	}

	/** On an episode's own page: every source and quality for it, to stream another copy. */
	@JvmStatic
	fun sourcesForEpisode(context: Context, item: BaseItemDto) = withEpisode(context, item) { tmdbId, s, e ->
		episodeOptions(context, tmdbId, CatalogShowEpisode(s, e))
	}

	/** The episode's show TMDB ID and numbers (the show item carries the ID). */
	private fun withEpisode(context: Context, item: BaseItemDto, action: suspend (Int, Int, Int) -> Unit) {
		val seriesId = item.seriesId
		val s = item.parentIndexNumber
		val e = item.indexNumber
		if (seriesId == null || s == null || e == null) {
			toast(context, "This episode has no season and episode number.")
			return
		}
		scope(context).launch {
			val series = try {
				withContext(Dispatchers.IO) { api.userLibraryApi.getItem(itemId = seriesId).content }
			} catch (err: CancellationException) {
				throw err
			} catch (err: Exception) {
				toast(context, "Could not read the show: ${err.message}")
				return@launch
			}
			val tmdbId = series.providerIds?.entries?.firstOrNull { it.key.equals("Tmdb", ignoreCase = true) }?.value?.toIntOrNull()
			if (tmdbId == null) toast(context, "Jellyfin has not identified this show on TMDB.")
			else action(tmdbId, s, e)
		}
	}

	/** The show's TMDB ID, if it is a series Jellyfin has identified. */
	@JvmStatic
	fun showTmdbIdOf(item: BaseItemDto?): Int? {
		if (item?.type != BaseItemKind.SERIES) return null
		return item.providerIds?.entries
			?.firstOrNull { it.key.equals("Tmdb", ignoreCase = true) }
			?.value?.toIntOrNull()
	}

	/** Show -> season -> episode -> source and quality -> play. */
	@JvmStatic
	fun episodes(context: Context, tmdbId: Int, refresh: Boolean = false) {
		var job: Job? = null
		val wait = busy(context, if (refresh) "Checking the sites again…"
		else "Checking which episodes are available…\nThe first check of a show can take a minute.") { job }
		job = scope(context).launch {
			val show = try {
				catalog.show(tmdbId, refresh)
			} catch (err: CancellationException) {
				throw err
			} catch (err: CatalogException) {
				wait.dismiss()
				toast(context, err.message)
				return@launch
			}
			wait.dismiss()
			pickSeason(context, tmdbId, show)
		}
	}

	private fun pickSeason(context: Context, tmdbId: Int, show: CatalogShow) {
		val seasons = show.seasons
		val builder = AlertDialog.Builder(context)
			.setTitle(show.show.display)
			.setNeutralButton("Check sites again") { _, _ -> episodes(context, tmdbId, refresh = true) }
			.setNegativeButton(android.R.string.cancel, null)
		if (seasons.none { it.available > 0 }) {
			builder.setMessage("No site has any episodes of this show yet.").show()
			return
		}
		builder.setItems(seasons.map { s ->
			"Season ${s.season} · ${s.available} of ${s.episodes.size} episodes available"
		}.toTypedArray()) { _, which -> pickEpisode(context, tmdbId, show, seasons[which]) }.show()
	}

	private fun pickEpisode(context: Context, tmdbId: Int, show: CatalogShow, season: CatalogSeason) {
		val labels = season.episodes.map { e ->
			val what = when {
				e.options == 0 -> "no source"
				else -> listOfNotNull(e.bestQuality?.substringBefore(","), e.sources.joinToString(", ")).joinToString(" · ")
			}
			"${e.episode}. ${e.title.ifBlank { e.code }} · $what" + if (e.inLibrary) " · in library" else ""
		}
		AlertDialog.Builder(context)
			.setTitle("${show.show.title} · Season ${season.season}")
			.setItems(labels.toTypedArray()) { _, which ->
				val e = season.episodes[which]
				if (e.options == 0) toast(context, "No site has ${e.code} yet.")
				else episodeOptions(context, tmdbId, e)
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun episodeOptions(context: Context, tmdbId: Int, e: CatalogShowEpisode) {
		var job: Job? = null
		val wait = busy(context, "Checking ${e.code}…") { job }
		job = scope(context).launch {
			val detail = try {
				catalog.episode(tmdbId, e.season, e.episode)
			} catch (err: CancellationException) {
				throw err
			} catch (err: CatalogException) {
				wait.dismiss()
				toast(context, err.message)
				return@launch
			}
			wait.dismiss()
			val best = detail.options.firstOrNull { it.index == detail.best }
			val ordered = byQuality(detail.options, best)
			AlertDialog.Builder(context)
				.setTitle("${detail.show.title} ${e.code} · ${detail.episode.title}")
				.setItems(ordered.map { label(it, it == best) }.toTypedArray()) { _, which ->
					playEpisode(context, tmdbId, detail, ordered[which])
				}
				.setNegativeButton(android.R.string.cancel, null)
				.show()
		}
	}

	private fun playEpisode(context: Context, tmdbId: Int, detail: CatalogEpisode, option: CatalogOption) {
		var job: Job? = null
		val code = "S%02dE%02d".format(detail.episode.season, detail.episode.episode)
		val wait = busy(context, "Adding ${detail.show.title} $code to your library…") { job }
		job = scope(context).launch {
			try {
				val result = catalog.streamEpisode(tmdbId, detail.episode.season, detail.episode.episode, option.index)
				wait.dismiss()
				playbackHelper.retrieveAndPlay(result.itemId.toUUID(), false, context)
			} catch (err: CancellationException) {
				throw err
			} catch (err: CatalogException) {
				wait.dismiss()
				toast(context, err.message)
			}
		}
	}

	/** A card in a home row: a download, something in the library, or a title to get. */
	fun openHomeItem(context: Context, item: CatalogSearchItem) {
		val job = item.job
		val libraryItem = item.library?.itemIds?.firstOrNull()
		when {
			job != null -> downloadMenu(context, job)
			libraryItem != null -> navigation.navigate(Destinations.itemDetails(libraryItem.toUUID()))
			else -> showSearchResult(context, item)
		}
	}

	/** Just started a download: watch it now, as it arrives, or let it run. */
	private fun offerWatch(context: Context, job: CatalogJob) {
		val waiting = if (job.state == "queued") " It is waiting behind other downloads; Watch now starts it straight away." else ""
		AlertDialog.Builder(context)
			.setTitle("Downloading ${job.title}")
			.setMessage("${job.quality.substringBefore(",")} · it appears in your library when it finishes, " +
				"and in the Downloads row on the home screen meanwhile.$waiting")
			.setPositiveButton("Watch now") { _, _ -> watchDownload(context, job) }
			.setNegativeButton(android.R.string.ok, null)
			.show()
	}

	/** A download's progress, with Watch now and Cancel. */
	fun downloadMenu(context: Context, job: CatalogJob) {
		val active = job.state in setOf("queued", "downloading")
		val message = when (job.state) {
			"queued" -> "Waiting for the downloads ahead of it."
			"downloading" -> "Downloading: ${job.percent?.toInt() ?: 0}%."
			"cancelling" -> "Cancelling…"
			"done" -> "Downloaded. It plays from the server."
			"failed" -> "The download failed: ${job.error ?: "unknown error"}"
			else -> job.state
		}
		val builder = AlertDialog.Builder(context)
			.setTitle(job.title)
			.setMessage(listOf(message, job.quality.substringBefore(",")).joinToString("\n"))
			.setNegativeButton(android.R.string.cancel, null)
		if (active || job.state == "done") builder.setPositiveButton(if (active) "Watch now" else "Play") { _, _ -> watchDownload(context, job) }
		if (active) builder.setNeutralButton("Cancel download") { _, _ ->
			scope(context).launch {
				try {
					catalog.cancelDownload(job.id)
					toast(context, "Cancelled ${job.title}.")
				} catch (err: CatalogException) {
					toast(context, err.message)
				}
			}
		}
		builder.show()
	}

	private fun watchDownload(context: Context, job: CatalogJob) {
		var task: Job? = null
		val wait = busy(context, "Getting ${job.title} ready…") { task }
		task = scope(context).launch {
			try {
				val result = catalog.watchDownload(job.id)
				wait.dismiss()
				playbackHelper.retrieveAndPlay(result.itemId.toUUID(), false, context)
			} catch (err: CancellationException) {
				throw err
			} catch (err: CatalogException) {
				wait.dismiss()
				toast(context, err.message)
			}
		}
	}

	private fun scope(context: Context): CoroutineScope =
		(context.getActivity() as? LifecycleOwner)?.lifecycleScope ?: MainScope()

	/** A dialog that says what is happening; Cancel stops the job. */
	private fun busy(context: Context, message: String, job: () -> Job?): AlertDialog =
		AlertDialog.Builder(context)
			.setMessage(message)
			.setNegativeButton(android.R.string.cancel) { _, _ -> job()?.cancel() }
			.setCancelable(true)
			.setOnCancelListener { job()?.cancel() }
			.show()

	private fun choose(context: Context, tmdbId: Int, mode: Mode, refresh: Boolean = false) {
		var job: Job? = null
		val wait = busy(context, if (refresh) "Checking the sites again…" else "Checking sources…\nThe first check of a film can take up to a minute.") { job }
		job = scope(context).launch {
			val film = try {
				catalog.film(tmdbId, refresh)
			} catch (err: CancellationException) {
				throw err
			} catch (err: CatalogException) {
				wait.dismiss()
				toast(context, err.message)
				return@launch
			}
			wait.dismiss()
			showOptions(context, tmdbId, film, mode)
		}
	}

	private fun showOptions(context: Context, tmdbId: Int, film: CatalogFilm, mode: Mode) {
		val usable = film.options.filter { mode == Mode.STREAM || !it.streamOnly }
		val best = film.options.firstOrNull { it.index == film.best }
		val ordered = byQuality(usable, best)

		val builder = AlertDialog.Builder(context)
			.setTitle((if (mode == Mode.STREAM) "Stream " else "Download ") + film.film.display)
			.setNeutralButton("Check sites again") { _, _ -> choose(context, tmdbId, mode, refresh = true) }
			.setNegativeButton(android.R.string.cancel, null)

		if (ordered.isEmpty()) {
			builder.setMessage(
				if (film.options.isEmpty()) "No source found for this film yet."
				else "This film can only be streamed from its source, not downloaded."
			).show()
			return
		}

		builder.setItems(ordered.map { label(it, it == best) }.toTypedArray()) { _, which ->
			val option = ordered[which]
			when (mode) {
				Mode.STREAM -> play(context, tmdbId, film, option)
				Mode.DOWNLOAD -> startDownload(context, tmdbId, film, option)
			}
		}.show()
	}

	private fun play(context: Context, tmdbId: Int, film: CatalogFilm, option: CatalogOption) {
		var job: Job? = null
		val wait = busy(context, "Adding ${film.film.display} to your library…") { job }
		job = scope(context).launch {
			try {
				val result = catalog.stream(tmdbId, option.index)
				wait.dismiss()
				playbackHelper.retrieveAndPlay(result.itemId.toUUID(), false, context)
			} catch (err: CancellationException) {
				throw err
			} catch (err: CatalogException) {
				wait.dismiss()
				toast(context, err.message)
			}
		}
	}

	private fun startDownload(context: Context, tmdbId: Int, film: CatalogFilm, option: CatalogOption) {
		if (option.inLibrary == "downloaded") {
			toast(context, "Already downloaded. Stream plays it from the server.")
			return
		}
		scope(context).launch {
			try {
				val job = catalog.download(tmdbId, option.index)
				if (job.state == "done") toast(context, "Downloaded. It is in your library.")
				else offerWatch(context, job)
			} catch (err: CatalogException) {
				toast(context, err.message)
			}
		}
	}

	/** "★ 1080p · MP4 · 1.9 GB · Internet Archive · slow to start" */
	/** Highest quality first (4K, 1080p, 720p...); within one, the best pick (★) first. */
	private fun byQuality(options: List<CatalogOption>, best: CatalogOption?) =
		options.sortedWith(compareByDescending<CatalogOption> { it.height ?: -1 }.thenBy { it != best })

	fun label(o: CatalogOption, best: Boolean): String {
		val parts = mutableListOf<String>()
		parts += when {
			o.height == null -> o.quality.substringBefore(",")
			o.height >= 2000 -> "4K"
			else -> "${o.height}p"
		}
		o.name.substringAfterLast('.', "").takeIf { it.isNotEmpty() }?.let { parts += it.uppercase(Locale.ROOT) }
		o.sizeBytes?.let { parts += size(it) }
		parts += o.sourceLabel
		if (!o.directPlay && !o.streamOnly) parts += "server converts"
		if (o.fastStart == false) parts += "slow to start"
		if (o.streamOnly) parts += "stream only"
		when (o.inLibrary) {
			"downloaded" -> parts += "✓ downloaded"
			"streamed" -> parts += "in library"
		}
		o.download?.let { job ->
			when (job.state) {
				"queued" -> parts += "download queued"
				"downloading" -> parts += "downloading ${job.percent?.toInt() ?: 0}%"
				"failed" -> parts += "download failed"
			}
		}
		return (if (best) "★ " else "") + parts.joinToString(" · ")
	}

	private fun size(bytes: Long): String = when {
		bytes >= 1_000_000_000 -> String.format(Locale.ROOT, "%.1f GB", bytes / 1e9)
		else -> String.format(Locale.ROOT, "%d MB", bytes / 1_000_000)
	}

	private fun toast(context: Context, message: String?) =
		Toast.makeText(context, message ?: "Something went wrong", Toast.LENGTH_LONG).show()
}
