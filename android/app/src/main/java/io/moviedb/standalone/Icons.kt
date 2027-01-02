package io.moviedb.standalone

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

// Routes and settings payloads share Lucide resources with local actions.
private fun iconResource(name: String) = when (name) {
    HOME, "film" -> R.drawable.lucide_film
    DISCOVER, "compass" -> R.drawable.lucide_compass
    SOURCES, "database" -> R.drawable.lucide_database
    "/media" -> R.drawable.lucide_palette
    "/catalog" -> R.drawable.lucide_layout_grid
    "/favorites" -> R.drawable.lucide_bookmark
    "/tv/charts", "activity" -> R.drawable.lucide_activity
    "/tv/awards", "sparkles" -> R.drawable.lucide_sparkles
    "heart" -> R.drawable.lucide_heart
    "undo" -> R.drawable.lucide_undo_2
    "clock" -> R.drawable.lucide_clock
    "star" -> R.drawable.lucide_star
    "tv" -> R.drawable.lucide_tv
    "user" -> R.drawable.lucide_user_round
    "/settings" -> R.drawable.lucide_settings
    "/tasks" -> R.drawable.lucide_list_todo
    "back" -> R.drawable.lucide_chevron_left
    "next" -> R.drawable.lucide_chevron_right
    "chevron-up" -> R.drawable.lucide_chevron_up
    "chevron-down" -> R.drawable.lucide_chevron_down
    "maximize" -> R.drawable.lucide_maximize_2
    "minimize" -> R.drawable.lucide_minimize_2
    "list" -> R.drawable.lucide_list
    "refresh" -> R.drawable.lucide_refresh_cw
    "external" -> R.drawable.lucide_external_link
    "menu" -> R.drawable.lucide_ellipsis
    "close", "x" -> R.drawable.lucide_x
    "check" -> R.drawable.lucide_check
    "search" -> R.drawable.lucide_search
    "pencil" -> R.drawable.lucide_pencil
    "plug" -> R.drawable.lucide_plug
    "library" -> R.drawable.lucide_library
    "trash-2" -> R.drawable.lucide_trash_2
    "cloud-upload", "cloud-check" -> R.drawable.lucide_cloud_upload
    "shield-check" -> R.drawable.lucide_check
    "chart-column" -> R.drawable.lucide_chart_column
    "image" -> R.drawable.lucide_image
    "circle-play" -> R.drawable.lucide_circle_play
    "hourglass" -> R.drawable.lucide_hourglass
    "theme" -> R.drawable.lucide_moon
    "folder" -> R.drawable.lucide_folder
    "folder-search" -> R.drawable.lucide_folder_search
    "circle-check" -> R.drawable.lucide_circle_check
    "triangle-alert" -> R.drawable.lucide_triangle_alert
    "network" -> R.drawable.lucide_network
    "download" -> R.drawable.lucide_download
    "plus" -> R.drawable.lucide_plus
    "alert" -> R.drawable.lucide_circle_alert
    "video" -> R.drawable.lucide_file_video_camera
    "link" -> R.drawable.lucide_link
    "hard-drive" -> R.drawable.lucide_hard_drive
    "eye-off" -> R.drawable.lucide_eye_off
    "play" -> R.drawable.lucide_play
    "pause" -> R.drawable.lucide_pause
    "skip-back" -> R.drawable.lucide_rotate_ccw
    "skip-forward" -> R.drawable.lucide_rotate_cw
    "pip" -> R.drawable.lucide_picture_in_picture_2
    "rotate" -> R.drawable.lucide_rotate_cw_square
    "audio" -> R.drawable.lucide_audio_lines
    "captions" -> R.drawable.lucide_captions
    else -> R.drawable.lucide_ellipsis
}

@Composable
internal fun Glyph(name: String, tint: Color, modifier: Modifier = Modifier) {
    Icon(painterResource(iconResource(name)), contentDescription = null,
        modifier = modifier.size(20.dp), tint = tint)
}
