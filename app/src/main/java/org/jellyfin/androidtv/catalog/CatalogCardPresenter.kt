package org.jellyfin.androidtv.catalog

import android.view.ViewGroup
import android.widget.ImageView
import androidx.compose.foundation.Image
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.findViewTreeCompositionContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.leanback.widget.Presenter
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.composable.AsyncImage
import org.jellyfin.androidtv.ui.composable.item.ItemCard
import org.jellyfin.androidtv.ui.composable.item.ItemPreview

/** A poster card for a film from the catalog search (not in the library yet). */
class CatalogCardPresenter : Presenter() {
	override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
		val view = ComposeView(parent.context).apply {
			setParentCompositionContext(parent.findViewTreeCompositionContext())
			setViewTreeLifecycleOwner(parent.findViewTreeLifecycleOwner())
			setViewTreeSavedStateRegistryOwner(parent.findViewTreeSavedStateRegistryOwner())
			isFocusable = true
			isFocusableInTouchMode = true
		}
		return CatalogCardViewHolder(view)
	}

	override fun onBindViewHolder(viewHolder: ViewHolder, item: Any?) {
		(viewHolder as? CatalogCardViewHolder)?.item?.value = item as? CatalogSearchItem
	}

	override fun onUnbindViewHolder(viewHolder: ViewHolder) {
		(viewHolder as? CatalogCardViewHolder)?.item?.value = null
	}

	private class CatalogCardViewHolder(composeView: ComposeView) : ViewHolder(composeView) {
		val item = MutableStateFlow<CatalogSearchItem?>(null)
		private val focused = MutableStateFlow(false)

		init {
			composeView.setContent {
				val item by item.collectAsState()
				val focused by focused.collectAsState()
				item?.let { CatalogCard(it, focused) }
			}
			composeView.onFocusChangeListener = { _, hasFocus -> focused.value = hasFocus }
		}
	}
}

@Composable
private fun CatalogCard(item: CatalogSearchItem, focused: Boolean) {
	val marquee = if (focused) Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 0) else Modifier
	// "1959 · 34 of 431 episodes" for a checked show, "1940 · Internet Archive" for a film.
	val episodes = item.episodes?.takeIf { it.available > 0 }?.let { "${it.available} of ${it.total} episodes" }
	val subtitle = item.note ?: (episodes ?: item.sources.firstOrNull()?.label)?.let { what ->
		listOfNotNull(item.year?.toString(), what).joinToString(" · ")
	} ?: item.year?.toString()

	ItemPreview(
		card = {
			ItemCard(
				image = {
					if (item.posterUrl != null) {
						AsyncImage(
							url = item.posterUrl,
							aspectRatio = 2f / 3f,
							scaleType = ImageView.ScaleType.CENTER_CROP,
							modifier = Modifier.fillMaxSize(),
						)
					} else {
						Image(
							painter = painterResource(R.drawable.ic_clapperboard),
							contentDescription = null,
							modifier = Modifier
								.fillMaxSize(0.4f)
								.align(Alignment.Center),
						)
					}
				},
				modifier = Modifier.size(100.dp, 150.dp),
			)
		},
		title = {
			Text(
				text = item.title,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
				textAlign = TextAlign.Center,
				modifier = marquee,
			)
		},
		subtitle = subtitle?.let { text ->
			{
				Text(
					text = text,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					textAlign = TextAlign.Center,
					modifier = marquee,
				)
			}
		},
	)
}
