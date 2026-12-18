package com.theoriacodex.app.series

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.ui.components.MoreLessText
import com.theoriacodex.domain.series.Series
@Composable
internal fun SeriesAbout(series: Series, onSearchGenre: ((String) -> Unit)?) {
    val description = series.description
    val hasGenres = series.genres.isNotEmpty()
    if (description == null && !hasGenres) return
    var expanded by rememberSaveable(series.id) { mutableStateOf(false) }
    MoreLessText(
        text = description,
        expanded = expanded,
        onToggle = { expanded = !expanded },
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        top = { Text("About this series", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) },
        hidden = if (hasGenres) ({ SeriesGenreChips(series.genres, onSearchGenre) }) else null,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeriesGenreChips(genres: List<String>, onSearchGenre: ((String) -> Unit)?) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        genres.forEach { genre ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = if (onSearchGenre != null) Modifier.clickable(role = Role.Button) { onSearchGenre(genre) } else Modifier,
            ) {
                Text(
                    text = genre,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}
