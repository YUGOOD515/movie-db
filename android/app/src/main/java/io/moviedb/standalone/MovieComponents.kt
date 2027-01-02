package io.moviedb.standalone

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun CircleAction(icon: String, label: String, overImage: Boolean = false, onClick: () -> Unit) {
    val ink = if (overImage) Color.White else MaterialTheme.colorScheme.onSurface
    val fill = if (overImage) Color.Black.copy(.48f) else ink.copy(.08f)
    Box(Modifier.size(MovieLayout.touch).clip(CircleShape).pressable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label }, Alignment.Center) {
        Box(Modifier.size(MovieLayout.circle).background(fill, CircleShape)
            .border(.7.dp, ink.copy(.12f), CircleShape), Alignment.Center) {
            Glyph(icon, ink)
        }
    }
}

@Composable
internal fun PageHeader(
    title: String, back: (() -> Unit)? = null, menu: List<MenuAction> = emptyList(),
    count: Int? = null,
    modifier: Modifier = Modifier,
    search: (@Composable (Modifier) -> Unit)? = null
) {
    val edge = LocalPageEdge.current
    val inset = MovieLayout.touchInset
    val slot = LocalIslandSlot.current
    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical = MovieLayout.headerInset)) {
        val scale = LocalDensity.current.fontScale
        val showCount = maxWidth >= 360.dp && scale <= 1.3f
        val inline = search != null && maxWidth >= MovieLayout.inlineSearch && scale <= 1.3f
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = MovieLayout.headerHeight)
                .padding(start = if (back != null) edge - inset else edge,
                    end = if (menu.isEmpty()) edge else edge - inset),
                verticalAlignment = Alignment.CenterVertically) {
                if (slot == IslandSlot.Leading) Spacer(Modifier.width(MovieLayout.islandSlot))
                if (back != null) {
                    CircleAction("back", "返回", onClick = back)
                    Spacer(Modifier.width(MovieLayout.gap - inset))
                    if (slot == IslandSlot.AfterBack) Spacer(Modifier.width(MovieLayout.islandSlot))
                }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(MovieLayout.gap),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f, fill = false),
                        style = if (back == null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (count != null && showCount) {
                        Text("$count 部作品", style = MaterialTheme.typography.bodyMedium.tabular,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                if (inline) search?.invoke(Modifier.width(320.dp).padding(end = MovieLayout.gap - inset))
                MenuButton(actions = menu)
            }
            if (!inline) search?.invoke(Modifier.fillMaxWidth().padding(horizontal = edge, vertical = 4.dp))
        }
    }
}

@Composable
internal fun SearchField(value: String, placeholder: String, modifier: Modifier = Modifier, change: (String) -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    var focused by remember { mutableStateOf(false) }
    BasicTextField(
        value, change, modifier.heightIn(min = MovieLayout.touch).onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = placeholder },
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = ink),
        singleLine = true, cursorBrush = SolidColor(ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search)
    ) { input ->
        Row(Modifier.padding(vertical = MovieLayout.touchInset).heightIn(min = MovieLayout.circle)
            .background(ink.copy(.08f), CircleShape)
            .border(1.dp, if (focused) ink.copy(.42f) else Color.Transparent, CircleShape)
            .padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph("search", ink.copy(.68f), Modifier.size(18.dp))
            Box(Modifier.weight(1f).padding(start = 10.dp, end = 8.dp)) {
                if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyMedium,
                    color = ink.copy(.66f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                input()
            }
            if (value.isNotEmpty()) IconButton({ change("") },
                Modifier.size(MovieLayout.circle).semantics { contentDescription = "清空搜索" }) {
                Glyph("close", ink.copy(.75f), Modifier.size(18.dp))
            }
        }
    }
}

@Composable
internal fun MovieFilter(selected: Boolean, label: String, dropdown: Boolean = false, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    FilterChip(selected, onClick, {
        Text(label, Modifier.widthIn(max = 200.dp), style = MaterialTheme.typography.labelMedium,
            maxLines = 1, overflow = if (dropdown) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis)
    },
        shape = CircleShape, border = null,
        trailingIcon = if (dropdown) { { Glyph("chevron-down", LocalContentColor.current, Modifier.size(14.dp)) } } else null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = ink.copy(.08f), labelColor = ink.copy(.85f),
            selectedContainerColor = ink, selectedLabelColor = MaterialTheme.colorScheme.background
        ))
}

@Composable
internal fun PosterCard(poster: String, title: String, facts: String, modifier: Modifier = Modifier,
                        rating: String = "", placeholder: (@Composable () -> Unit)? = null, open: () -> Unit) {
    Column(modifier.pressable(onClick = open)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3).clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainer), Alignment.Center) {
            if (poster.isBlank()) placeholder?.invoke() else Artwork(poster, Modifier.fillMaxSize())
            if (rating.isNotBlank()) {
                Text(rating, Modifier.align(Alignment.BottomEnd)
                    .background(Color.Black.copy(.68f), RoundedCornerShape(topStart = 8.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp).semantics { contentDescription = "IMDb $rating" },
                    color = Color.White, style = MaterialTheme.typography.bodySmall.tabular, fontWeight = FontWeight.Bold)
            }
        }
        MediaCaption(title, facts)
    }
}

@Composable
internal fun MediaCaption(title: String, facts: String) {
    Text(title, Modifier.padding(top = 7.dp), style = MaterialTheme.typography.titleSmall,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(facts, style = MaterialTheme.typography.bodySmall.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}
