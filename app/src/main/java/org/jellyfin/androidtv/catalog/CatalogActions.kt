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
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.androidtv.util.getActivity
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

	/** For films found in search but not in the library yet: offer both. */
	fun showSearchResult(context: Context, item: CatalogSearchItem) {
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
			.setMessage(listOfNotNull(item.overview?.takeIf { it.isNotBlank() }, where).joinToString("\n\n"))
			.setPositiveButton("Stream") { _, _ -> stream(context, tmdbId) }
			.setNeutralButton("Download") { _, _ -> download(context, tmdbId) }
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	/** A show found in search: its description, then Episodes. */
	private fun showShow(context: Context, item: CatalogSearchItem) {
		val tmdbId = item.tmdbId ?: return
		val where = when {
			item.sources.isNotEmpty() -> "Found on " + item.sources.joinToString(", ") { it.label } + "."
			else -> "No source known yet. Episodes will check the sites now."
		}
		AlertDialog.Builder(context)
			.setTitle(item.display)
			.setMessage(listOfNotNull(item.overview?.takeIf { it.isNotBlank() }, where).joinToString("\n\n"))
			.setPositiveButton("Episodes") { _, _ -> episodes(context, tmdbId) }
			.setNegativeButton(android.R.string.cancel, null)
			.show()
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
			val ordered = listOfNotNull(best) + detail.options.filter { it != best }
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
		val ordered = listOfNotNull(best?.takeIf { it in usable }) + usable.filter { it != best }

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
				toast(context, when (job.state) {
					"downloading" -> "Downloading ${film.film.display}: ${job.percent?.let { "${it.toInt()}%" } ?: "starting"}. " +
						"It will appear in your library when it finishes."
					"queued" -> "Download queued: ${film.film.display}. It will appear in your library when it finishes."
					"done" -> "Downloaded. It is in your library."
					else -> "Download ${job.state}: ${job.error ?: film.film.display}"
				})
			} catch (err: CatalogException) {
				toast(context, err.message)
			}
		}
	}

	/** "★ 1080p · MP4 · 1.9 GB · Internet Archive · slow to start" */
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
