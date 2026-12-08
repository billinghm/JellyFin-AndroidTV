package org.jellyfin.androidtv.catalog

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.composable.AsyncImage
import org.jellyfin.androidtv.ui.composable.modifier.overscan
import org.koin.compose.koinInject
import timber.log.Timber

/**
 * The details page of a film or show that is not in the library yet: what
 * Jellyfin's own page shows (backdrop, genres, runtime, rating, cast...), from
 * TMDB, with Stream and Download (a show: Add to library, Download episodes).
 */
class CatalogDetailsFragment : Fragment() {
	companion object {
		const val ARGUMENT_ITEM = "item"
		private val json = Json { ignoreUnknownKeys = true }

		fun encode(item: CatalogSearchItem) = json.encodeToString(CatalogSearchItem.serializer(), item)
	}

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	) = content {
		val item = remember(arguments) {
			arguments?.getString(ARGUMENT_ITEM)?.let { json.decodeFromString(CatalogSearchItem.serializer(), it) }
		}
		if (item != null) CatalogDetailsScreen(item)
	}
}

private val Dim = Color(0xFFBBBBBB)

@Composable
private fun CatalogDetailsScreen(item: CatalogSearchItem) {
	val catalog = koinInject<CatalogApi>()
	val context = LocalContext.current
	val tmdbId = item.tmdbId
	var info by remember { mutableStateOf<CatalogInfo?>(null) }
	val firstButton = remember { FocusRequester() }

	LaunchedEffect(item) {
		if (tmdbId == null) return@LaunchedEffect
		info = try {
			catalog.info(item.kind, tmdbId)
		} catch (err: CancellationException) {
			throw err
		} catch (err: CatalogException) {
			Timber.w(err, "No details for ${item.kind} $tmdbId")
			null // the card's own title, poster and overview still show
		}
	}
	LaunchedEffect(firstButton) { if (tmdbId != null) firstButton.requestFocus() }

	Box(Modifier.fillMaxSize().background(Color.Black)) {
		info?.backdrop?.let { backdrop ->
			AsyncImage(
				url = backdrop,
				aspectRatio = 16f / 9f,
				scaleType = ImageView.ScaleType.CENTER_CROP,
				modifier = Modifier.fillMaxSize(),
			)
		}
		// Darker on the left and bottom, where the text is.
		Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
			0f to Color.Black.copy(alpha = 0.95f), 0.55f to Color.Black.copy(alpha = 0.75f), 1f to Color.Black.copy(alpha = 0.3f))))
		Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
			0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.9f))))

		Column(Modifier.fillMaxSize().overscan()) {
			Row(Modifier.fillMaxWidth().weight(1f)) {
				AsyncImage(
					url = info?.poster ?: item.posterUrl,
					aspectRatio = 2f / 3f,
					scaleType = ImageView.ScaleType.CENTER_CROP,
					modifier = Modifier.width(200.dp).height(300.dp).clip(RoundedCornerShape(8.dp)),
				)
				Spacer(Modifier.width(32.dp))
				Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
					Text(info?.title ?: item.title, fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Color.White,
						maxLines = 2, overflow = TextOverflow.Ellipsis)
					Text(facts(item, info), fontSize = 15.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
					info?.tagline?.let { Text(it, fontSize = 16.sp, fontStyle = FontStyle.Italic, color = Color.White) }
					(info?.overview ?: item.overview)?.takeIf { it.isNotBlank() }?.let {
						Text(it, fontSize = 16.sp, color = Color.White, maxLines = 5, overflow = TextOverflow.Ellipsis)
					}
					item.reason?.let { Text("Picked for you: $it", fontSize = 14.sp, color = Dim, maxLines = 2) }
					Text(availability(item), fontSize = 14.sp, color = Dim)
					info?.makers?.takeIf { it.isNotEmpty() }?.let {
						Text((if (item.isShow) "Created by " else "Directed by ") + it.joinToString(", "),
							fontSize = 14.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
					}
					Spacer(Modifier.height(8.dp))
					Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
						if (tmdbId != null) {
							if (item.isShow) {
								ActionButton("Add to library", Modifier.focusRequester(firstButton)) {
									CatalogActions.addShow(context, tmdbId, reopen = false)
								}
								ActionButton("Download episodes") { CatalogActions.downloadEpisodes(context, tmdbId) }
								ActionButton("Pick one episode") { CatalogActions.episodes(context, tmdbId) }
							} else {
								ActionButton("Stream", Modifier.focusRequester(firstButton)) { CatalogActions.stream(context, tmdbId) }
								ActionButton("Download") { CatalogActions.download(context, tmdbId) }
							}
						}
					}
				}
			}

			info?.cast?.takeIf { it.isNotEmpty() }?.let { cast ->
				Text("Cast", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
				Spacer(Modifier.height(8.dp))
				LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(end = 48.dp)) {
					items(cast) { CastCard(it) }
				}
			}
		}
	}
}

@Composable
private fun ActionButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
	Button(onClick = onClick, modifier = modifier) {
		Text(label, fontSize = 16.sp)
	}
}

/** Focusable, so the row can be scrolled with the remote; nothing to open. */
@Composable
private fun CastCard(member: CatalogCastMember) {
	val interaction = remember { MutableInteractionSource() }
	val focused by interaction.collectIsFocusedAsState()
	Column(
		horizontalAlignment = Alignment.CenterHorizontally,
		modifier = Modifier.width(110.dp).focusable(interactionSource = interaction),
	) {
		Box(
			Modifier.size(90.dp).clip(CircleShape).background(Color(0xFF333333))
				.border(2.dp, if (focused) Color.White else Color.Transparent, CircleShape),
			contentAlignment = Alignment.Center,
		) {
			if (member.photo != null) {
				AsyncImage(url = member.photo, aspectRatio = 1f, scaleType = ImageView.ScaleType.CENTER_CROP,
					modifier = Modifier.fillMaxSize())
			} else {
				Text(member.name.split(" ").mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString(""),
					fontSize = 24.sp, color = Color.White)
			}
		}
		Spacer(Modifier.height(6.dp))
		Text(member.name, fontSize = 13.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
			textAlign = TextAlign.Center)
		member.role?.let {
			Text(it, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
		}
	}
}

/** "2009 · 2h 42m · M · ★ 7.6 · Action, Adventure" or "2005–2008 · 3 seasons · TV-Y7 · ★ 8.7 · Animation". */
private fun facts(item: CatalogSearchItem, info: CatalogInfo?): String {
	val year = info?.year ?: item.year
	val years = when {
		year == null -> null
		!item.isShow -> "$year"
		info?.lastYear != null && info.lastYear != year -> "$year–${info.lastYear}"
		info?.status == "Returning Series" -> "$year–"
		else -> "$year"
	}
	val length = when {
		item.isShow -> info?.seasons?.let { if (it == 1) "1 season" else "$it seasons" }
		else -> info?.runtime?.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" }
	}
	val rating = info?.rating?.takeIf { info.votes > 0 }?.let { "★ $it" }
	val genres = info?.genres?.takeIf { it.isNotEmpty() }?.take(3)?.joinToString(", ")
	return listOfNotNull(years, length, info?.certification, rating, genres).joinToString("  ·  ")
}

/** Where it can be had, as the card knew it. */
private fun availability(item: CatalogSearchItem): String {
	val episodes = item.episodes?.takeIf { it.total > 0 }?.let { "${it.available} of ${it.total} episodes available" }
	return when {
		item.library != null -> "In your library."
		item.sources.isNotEmpty() -> listOfNotNull(episodes, "Found on " + item.sources.joinToString(", ") { it.label } + ".")
			.joinToString(". ")
		item.isShow && item.episodes != null -> "No site has any episodes of this show yet."
		item.isShow -> "Not checked yet. Add to library checks the sites now."
		else -> "No source known yet. Stream or Download will check the sites now."
	}
}
