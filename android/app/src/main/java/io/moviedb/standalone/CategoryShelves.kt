package io.moviedb.standalone

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

@Composable
internal fun ShelfRow(shelf: JSONObject, edge: Dp, open: (String) -> Unit) {
    val cards = remember(shelf) { shelf.rows("cards") }
    val ink = MaterialTheme.colorScheme.onSurface
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = edge), verticalAlignment = Alignment.CenterVertically) {
            Text(shelf.text("title"), Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
            TextButton({ open(shelf.text("url")) }) {
                Text("全部 · ${cards.size}", color = ink.copy(.75f), fontSize = 13.sp)
                Glyph("next", ink.copy(.75f), Modifier.size(14.dp))
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(cards, key = { it.text("url") }) { card ->
                PosterFan(card, Modifier.width(190.dp), open)
            }
        }
    }
}

@Composable
internal fun ShelfGrid(page: JSONObject, open: (String) -> Unit, back: () -> Unit) {
    val cards = remember(page) { page.rows("shelves").firstOrNull()?.rows("cards").orEmpty() }
    val ink = MaterialTheme.colorScheme.onSurface
    Column {
        Box(Modifier.fillMaxWidth().padding(16.dp, 8.dp).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            IconButton(back, Modifier.align(Alignment.CenterStart).semantics { contentDescription = "返回" },
                colors = IconButtonDefaults.iconButtonColors(containerColor = ink.copy(.09f))) { Glyph("back", ink) }
            Text(page.text("title"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        LazyVerticalGrid(GridCells.Adaptive(172.dp), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, LocalListBottom.current + 16.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(cards, key = { it.text("url") }) { card -> PosterFan(card, Modifier.fillMaxWidth(), open) }
        }
    }
}

@Composable
private fun PosterFan(card: JSONObject, modifier: Modifier, open: (String) -> Unit) {
    val images = remember(card) { card.strings("posters").take(3) }
    val ink = MaterialTheme.colorScheme.onSurface
    Column(modifier.clickable { open(card.text("url")) }, horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(129.dp), contentAlignment = Alignment.Center) {
            val width = minOf(68.dp, maxWidth * .37f)
            val shape = RoundedCornerShape(7.dp)
            // Draw the centre poster last so its title stays readable.
            val order = when (images.size) {
                3 -> listOf(1 to -1f, 2 to 1f, 0 to 0f)
                2 -> listOf(1 to .65f, 0 to -.65f)
                else -> listOf(0 to 0f)
            }
            for ((index, side) in order) {
                Box(Modifier.offset(x = width * .59f * side, y = if (side == 0f) 0.dp else 6.dp)
                    .rotate(side * 12f).width(width).aspectRatio(2f / 3).shadow(5.dp, shape)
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
            Text(card.text("count") + " 部", fontSize = 12.sp, color = ink.copy(.58f))
        }
    }
}
