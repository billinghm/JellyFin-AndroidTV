package org.jellyfin.androidtv.catalog

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.api.client.ApiClient
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/*
 * Client for pd-catalog (`catalog serve` in the JellyFinServer repo), which runs
 * on the same machine as Jellyfin, on port 8097. It finds films on public-domain
 * sites by TMDB ID and adds them to the Jellyfin library as a stream (.strm) or a
 * download.
 */

@Serializable
data class CatalogLibrary(
	@SerialName("item_ids") val itemIds: List<String> = emptyList(),
	@SerialName("on_disk") val onDisk: Boolean = false,
	val streamed: Boolean = false,
)

@Serializable
data class CatalogSite(val key: String, val label: String, val items: Int = 0, val how: String = "title")

@Serializable
data class CatalogSearchItem(
	@SerialName("tmdb_id") val tmdbId: Int? = null,
	val title: String,
	val year: Int? = null,
	val overview: String? = null,
	val poster: String? = null,
	val library: CatalogLibrary? = null,
	val sources: List<CatalogSite> = emptyList(),
	/** "movie" or "tv": TMDB numbers films and shows separately. */
	val kind: String = "movie",
	/** Shows only, from the last check of the show: episodes some site has, of how many. */
	val episodes: CatalogEpisodeCount? = null,
	/** Home rows: a site or the library has it now. */
	val available: Boolean = false,
	/** Home "Picked for you": why the LLM picked it. */
	val reason: String? = null,
	/** Home "Downloads": the job's state in words, and the job. */
	val note: String? = null,
	val job: CatalogJob? = null,
) {
	val display get() = if (year != null) "$title ($year)" else title
	val isShow get() = kind == "tv"

	/** TMDB's poster at a size a TV card needs, not the multi-megabyte original. */
	val posterUrl get() = poster?.replace("/t/p/original/", "/t/p/w342/")
}

/** A film's or show's details page, from TMDB (/api/info). */
@Serializable
data class CatalogInfo(
	@SerialName("tmdb_id") val tmdbId: Int,
	val kind: String = "movie",
	val title: String,
	val year: Int? = null,
	@SerialName("last_year") val lastYear: Int? = null,
	val tagline: String? = null,
	val overview: String? = null,
	val genres: List<String> = emptyList(),
	/** Minutes: the film's, or a show's usual episode. */
	val runtime: Int? = null,
	val rating: Double? = null,
	val votes: Int = 0,
	val certification: String? = null,
	val poster: String? = null,
	val backdrop: String? = null,
	/** A film's directors, a show's creators. */
	val makers: List<String> = emptyList(),
	val cast: List<CatalogCastMember> = emptyList(),
	val status: String? = null,
	val seasons: Int? = null,
	val episodes: Int? = null,
	val networks: List<String> = emptyList(),
)

@Serializable
data class CatalogCastMember(val name: String, val role: String? = null, val photo: String? = null)

@Serializable
data class CatalogEpisodeCount(val available: Int = 0, val total: Int = 0)

@Serializable
data class CatalogGroup(
	val key: String,
	val title: String,
	val items: List<CatalogSearchItem> = emptyList(),
	val kind: String = "movie",
)

@Serializable
data class CatalogSearch(val groups: List<CatalogGroup> = emptyList())

@Serializable
data class CatalogHomeRow(
	val key: String,
	val title: String,
	val kind: String = "movie",
	val items: List<CatalogSearchItem> = emptyList(),
)

@Serializable
data class CatalogHome(val rows: List<CatalogHomeRow> = emptyList())

@Serializable
data class CatalogJob(
	val id: Int,
	/** queued, downloading, cancelling, done, failed or cancelled. */
	val state: String,
	@SerialName("tmdb_id") val tmdbId: Int? = null,
	val kind: String = "movie",
	val title: String = "",
	val quality: String = "",
	val percent: Double? = null,
	val error: String? = null,
	@SerialName("item_id") val itemId: String? = null,
	val season: Int? = null,
	val episode: Int? = null,
)

@Serializable
data class CatalogOption(
	val index: Int,
	@SerialName("source_label") val sourceLabel: String = "",
	val quality: String = "",
	val name: String = "",
	val height: Int? = null,
	@SerialName("direct_play") val directPlay: Boolean = false,
	@SerialName("fast_start") val fastStart: Boolean? = null,
	@SerialName("size_bytes") val sizeBytes: Long? = null,
	@SerialName("stream_only") val streamOnly: Boolean = false,
	@SerialName("in_library") val inLibrary: String? = null,
	val download: CatalogJob? = null,
)

@Serializable
data class CatalogFilmInfo(val title: String, val year: Int? = null) {
	val display get() = if (year != null) "$title ($year)" else title
}

@Serializable
data class CatalogFilm(
	val film: CatalogFilmInfo,
	val best: Int? = null,
	val options: List<CatalogOption> = emptyList(),
)

@Serializable
data class CatalogShowInfo(@SerialName("tmdb_id") val tmdbId: Int, val title: String, val year: Int? = null) {
	val display get() = if (year != null) "$title ($year)" else title
}

@Serializable
data class CatalogShowEpisode(
	val season: Int,
	val episode: Int,
	val title: String = "",
	@SerialName("air_date") val airDate: String? = null,
	/** How many source/quality options there are; 0 = no site has it. */
	val options: Int = 0,
	@SerialName("best_quality") val bestQuality: String? = null,
	val sources: List<String> = emptyList(),
	@SerialName("in_library") val inLibrary: Boolean = false,
	/** "downloaded", "streamed" or null. */
	val library: String? = null,
	/** Some site has a copy that can be downloaded (not only streamed). */
	val downloadable: Boolean = false,
	@SerialName("download_bytes") val downloadBytes: Long? = null,
	val download: CatalogJob? = null,
) {
	val code get() = "S%02dE%02d".format(season, episode)
	val downloading get() = download?.state == "queued" || download?.state == "downloading"
}

@Serializable
data class CatalogSeason(val season: Int, val available: Int = 0, val episodes: List<CatalogShowEpisode> = emptyList())

@Serializable
data class CatalogShow(
	val show: CatalogShowInfo,
	val seasons: List<CatalogSeason> = emptyList(),
	/** The show's Jellyfin item, once any episode is in the library. */
	@SerialName("item_id") val itemId: String? = null,
)

@Serializable
data class CatalogAddResult(
	@SerialName("item_id") val itemId: String,
	val added: Int = 0,
	@SerialName("in_library") val inLibrary: Int = 0,
	val title: String = "",
)

@Serializable
data class CatalogSkipped(val episode: String, val why: String)

@Serializable
data class CatalogBatch(
	val jobs: List<CatalogJob> = emptyList(),
	val skipped: List<CatalogSkipped> = emptyList(),
	@SerialName("total_bytes") val totalBytes: Long = 0,
)

@Serializable
data class CatalogEpisodeRef(val season: Int, val episode: Int, val title: String = "")

@Serializable
data class CatalogEpisode(
	val show: CatalogShowInfo,
	val episode: CatalogEpisodeRef,
	val best: Int? = null,
	val options: List<CatalogOption> = emptyList(),
)

@Serializable
data class CatalogStreamResult(@SerialName("item_id") val itemId: String, val quality: String = "")

@Serializable
private data class CatalogError(val error: String? = null)

class CatalogException(message: String) : Exception(message)

class CatalogApi(private val api: ApiClient) {
	companion object {
		const val PORT = 8097
	}

	private val json = Json { ignoreUnknownKeys = true }

	/** The catalog runs next to Jellyfin: same host, its own port. */
	val baseUrl: String?
		get() = api.baseUrl?.let(Uri::parse)?.takeIf { it.host != null }?.let { "${it.scheme}://${it.host}:$PORT" }

	/** Films and shows TMDB knows for this text, grouped by whether a site has them. */
	suspend fun search(query: String): CatalogSearch =
		json.decodeFromString(call("GET", "/api/search?kinds=movie,tv&q=" + URLEncoder.encode(query, "UTF-8"), timeoutMs = 30_000))

	/** The details page for a film ("movie") or show ("tv"). */
	suspend fun info(kind: String, tmdbId: Int): CatalogInfo =
		json.decodeFromString(call("GET", "/api/info/$kind/$tmdbId", timeoutMs = 30_000))

	/** Every source and quality for a film. The first check of a film visits the sites and can take ~30 s. */
	suspend fun film(tmdbId: Int, refresh: Boolean = false): CatalogFilm =
		json.decodeFromString(call("GET", "/api/film/$tmdbId" + if (refresh) "?refresh=1" else "", timeoutMs = 180_000))

	/** Add the option to the library as a stream (or use the download), and return the version to play. */
	suspend fun stream(tmdbId: Int, option: Int): CatalogStreamResult =
		json.decodeFromString(call("POST", "/api/film/$tmdbId/stream", """{"option":$option}""", timeoutMs = 120_000))

	suspend fun download(tmdbId: Int, option: Int): CatalogJob =
		json.decodeFromString(call("POST", "/api/film/$tmdbId/download", """{"option":$option}""", timeoutMs = 60_000))

	/** A show's seasons and episodes. The first check of a show visits the sites. */
	suspend fun show(tmdbId: Int, refresh: Boolean = false): CatalogShow =
		json.decodeFromString(call("GET", "/api/show/$tmdbId" + if (refresh) "?refresh=1" else "", timeoutMs = 300_000))

	suspend fun episode(tmdbId: Int, season: Int, episode: Int): CatalogEpisode =
		json.decodeFromString(call("GET", "/api/show/$tmdbId/episode/$season/$episode", timeoutMs = 120_000))

	suspend fun streamEpisode(tmdbId: Int, season: Int, episode: Int, option: Int): CatalogStreamResult =
		json.decodeFromString(call("POST", "/api/show/$tmdbId/episode/$season/$episode/stream",
			"""{"option":$option}""", timeoutMs = 120_000))

	/** Every available episode into the library as a stream; returns the show's item. */
	suspend fun addShow(tmdbId: Int): CatalogAddResult =
		json.decodeFromString(call("POST", "/api/show/$tmdbId/add", "{}", timeoutMs = 300_000))

	/** Download one episode: the given option, or the best one that can be downloaded. */
	suspend fun downloadEpisode(tmdbId: Int, season: Int, episode: Int, option: Int? = null): CatalogJob =
		json.decodeFromString(call("POST", "/api/show/$tmdbId/episode/$season/$episode/download",
			if (option != null) """{"option":$option}""" else "{}", timeoutMs = 120_000))

	suspend fun downloadSeason(tmdbId: Int, season: Int): CatalogBatch =
		json.decodeFromString(call("POST", "/api/show/$tmdbId/download", """{"season":$season}""", timeoutMs = 120_000))

	suspend fun downloadEpisodes(tmdbId: Int, episodes: List<Pair<Int, Int>>): CatalogBatch =
		json.decodeFromString(call("POST", "/api/show/$tmdbId/download",
			"""{"episodes":[${episodes.joinToString(",") { "[${it.first},${it.second}]" }}]}""", timeoutMs = 120_000))

	/** The home screen's rows for this Jellyfin user (their history drives the picks). */
	suspend fun home(userId: String?): CatalogHome =
		json.decodeFromString(call("GET", "/api/home" + (userId?.let { "?user=" + URLEncoder.encode(it, "UTF-8") } ?: ""),
			timeoutMs = 120_000))

	/** Play a download now, while it downloads; it starts at once if it was waiting its turn. */
	suspend fun watchDownload(jobId: Int): CatalogStreamResult =
		json.decodeFromString(call("POST", "/api/downloads/$jobId/watch", "{}", timeoutMs = 120_000))

	suspend fun cancelDownload(jobId: Int): CatalogJob =
		json.decodeFromString(call("POST", "/api/downloads/$jobId/cancel", "{}", timeoutMs = 15_000))

	suspend fun downloads(): List<CatalogJob> =
		json.decodeFromString(call("GET", "/api/downloads", timeoutMs = 15_000))

	private suspend fun call(method: String, path: String, body: String? = null, timeoutMs: Int): String =
		withContext(Dispatchers.IO) {
			val base = baseUrl ?: throw CatalogException("Not connected to a Jellyfin server")
			val conn = URL(base + path).openConnection() as HttpURLConnection
			try {
				conn.requestMethod = method
				conn.connectTimeout = 5_000
				conn.readTimeout = timeoutMs
				conn.setRequestProperty("Accept", "application/json")
				if (body != null) {
					conn.doOutput = true
					conn.setRequestProperty("Content-Type", "application/json")
					conn.outputStream.use { it.write(body.toByteArray()) }
				}
				val code = conn.responseCode
				val text = (if (code < 400) conn.inputStream else conn.errorStream)
					?.bufferedReader()?.use { it.readText() }.orEmpty()
				if (code >= 400) {
					val message = runCatching { json.decodeFromString<CatalogError>(text).error }.getOrNull()
					throw CatalogException(message ?: "The catalog answered $code")
				}
				text
			} catch (err: IOException) {
				throw CatalogException("Cannot reach the catalog at $base (${err.message})")
			} finally {
				conn.disconnect()
			}
		}
}
