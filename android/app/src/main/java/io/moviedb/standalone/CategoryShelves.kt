package io.moviedb.standalone

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

private fun fanWidth(posterWidth: Dp) = posterWidth * 1.5f + MovieLayout.gap / 2

@Composable
internal fun ShelfRow(shelf: JSONObject, edge: Dp, posterWidth: Dp, open: (String) -> Unit) {
    val cards = remember(shelf) { shelf.rows("cards") }
    val ink = MaterialTheme.colorScheme.onSurface
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = edge), verticalAlignment = Alignment.CenterVertically) {
            Text(shelf.text("title"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton({ open(shelf.text("url")) }) {
                Text("全部 · ${cards.size}", color = ink.copy(.75f), style = MaterialTheme.typography.labelMedium.tabular)
                Glyph("next", ink.copy(.75f), Modifier.size(14.dp))
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
            items(cards, key = { it.text("url") }) { card ->
                PosterFan(card, posterWidth, Modifier.width(fanWidth(posterWidth)), open)
            }
        }
    }
}

@Composable
internal fun ShelfGrid(page: JSONObject, open: (String) -> Unit, back: () -> Unit) {
    val cards = remember(page) { page.rows("shelves").firstOrNull()?.rows("cards").orEmpty() }
    val edge = LocalPageEdge.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val posterWidth = MovieLayout.homePosterWidth(maxWidth)
        Column {
            PageHeader(page.text("title"), back = back)
            LazyVerticalGrid(GridCells.Adaptive(posterWidth * 1.5f), contentPadding = PaddingValues(edge, 8.dp, edge, LocalListBottom.current + 16.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp), horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap)) {
                items(cards, key = { it.text("url") }) { card -> PosterFan(card, posterWidth, Modifier.fillMaxWidth(), open) }
            }
        }
    }
}

@Composable
private fun PosterFan(card: JSONObject, width: Dp, modifier: Modifier, open: (String) -> Unit) {
    val images = remember(card) { card.strings("posters").take(3) }
    val ink = MaterialTheme.colorScheme.onSurface
    Column(modifier.clickable { open(card.text("url")) }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(width * 1.75f).padding(bottom = width * .14f), contentAlignment = Alignment.Center) {
            val shape = MaterialTheme.shapes.small
            // Draw the centre poster last so its title stays readable.
            val order = when (images.size) {
                3 -> listOf(1 to -1f, 2 to 1f, 0 to 0f)
                2 -> listOf(1 to .65f, 0 to -.65f)
                else -> listOf(0 to 0f)
            }
            for ((index, side) in order) {
                Box(Modifier.offset(x = width * .20f * side, y = if (side == 0f) 0.dp else width * .06f)
                    .rotate(side * 6f).width(width).aspectRatio(2f / 3).shadow(5.dp, shape)
                    .clip(shape).background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center) {
                    if (images.isEmpty()) Glyph("film", ink.copy(.55f))
                    else Artwork(images[index], Modifier.fillMaxSize())
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(card.text("label"), Modifier.weight(1f, fill = false), fontSize = 14.sp, lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(card.text("count") + " 部", style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
