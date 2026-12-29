package io.moviedb.standalone

import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun TopMovies(page: JSONObject, open: (String) -> Unit, back: () -> Unit) {
    val movies = remember(page) { page.rows("items") }
    val edge = LocalPageEdge.current
    Column {
        PageHeader(page.text("title"), back = back)
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val wide = maxWidth >= 740.dp && LocalDensity.current.fontScale <= 1.3f
            val columns = if (wide) 6 else if (maxWidth >= 480.dp) 3 else 2
            val gap = if (maxWidth >= 992.dp) 24.dp else 16.dp
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.widthIn(max = 1320.dp).fillMaxSize(),
                contentPadding = PaddingValues(edge, 0.dp, edge, LocalListBottom.current + 16.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Muted(page.text("description") + " · ${movies.size} 部电影", Modifier.widthIn(max = 600.dp))
                }
                if (movies.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(page.text("empty_message"))
                }
                itemsIndexed(movies.take(3), span = { _, _ -> GridItemSpan(if (wide) 2 else maxLineSpan) }) { index, movie ->
                    RankedMovie(movie, index + 1) { open(movie.text("detail_url")) }
                }
                items(movies.drop(3)) { movie ->
                    Column(Modifier.padding(top = if (wide) 16.dp else 0.dp)
                        .pressable { open(movie.text("detail_url")) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3).clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainer), Alignment.Center) {
                            Glyph("film", MaterialTheme.colorScheme.onSurface.copy(.35f))
                            Artwork(movie.text("poster"), Modifier.fillMaxSize())
                        }
                        Text(movie.text("title"), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        MovieFacts(movie, featured = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun RankedMovie(movie: JSONObject, rank: Int, open: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface.copy(.42f)
    val outline = remember(ink) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.toArgb()
            style = Paint.Style.STROKE
            textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    }
    val title = movie.text("title")
    BoxWithConstraints(Modifier.fillMaxWidth().semantics { contentDescription = "第${rank}名，$title" }
        .pressable(onClick = open)) {
        val width = maxWidth
        val offset = (width * .15f).coerceAtMost(64.dp)
        Box(Modifier.fillMaxWidth().drawBehind {
            outline.textSize = offset.toPx() * 3.1f
            outline.strokeWidth = 1.6.dp.toPx()
            drawIntoCanvas {
                it.nativeCanvas.drawText(rank.toString(), offset.toPx(),
                    (size.height - outline.ascent() - outline.descent()) / 2, outline)
            }
        }.padding(start = offset).aspectRatio(16f / 9).clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainer)) {
            Artwork(movie.text("backdrop").ifBlank { movie.text("poster") }, Modifier.fillMaxSize())
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                listOf(Color.Black.copy(.08f), Color.Black.copy(.84f)))))
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(if (width < 300.dp) 10.dp else 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                if (movie.text("logo").isNotBlank()) {
                    Artwork(movie.text("logo"), Modifier.weight(1f).height((width * .16f).coerceAtMost(64.dp)),
                        logo = true, align = Alignment.BottomStart)
                } else {
                    Text(title, Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                MovieFacts(movie, featured = true)
            }
        }
    }
}

@Composable
private fun MovieFacts(movie: JSONObject, featured: Boolean) {
    val gold = if (featured || MaterialTheme.colorScheme.background.luminance() < .5f) Color(0xFFFFC107) else Color(0xFF906400)
    val facts = buildAnnotatedString {
        if (!featured) append(movie.text("type_label") + "  ")
        append(movie.text("year"))
        if (movie.text("rating").isNotBlank()) {
            withStyle(SpanStyle(color = gold)) { append("  ★ " + movie.text("rating")) }
        }
    }
    Text(facts, style = MaterialTheme.typography.bodySmall.tabular,
        color = if (featured) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}
