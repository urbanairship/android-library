package com.urbanairship.devapp.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ListItem
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.urbanairship.automation.compose.AirshipEmbeddedView

private const val EMBEDDED_ID = "embedded-1"
private const val ROWS_ABOVE = 8
private const val ROWS_BELOW = 4

/**
 * An embedded view below the fold of a `verticalScroll` column, to check that moving D-pad focus
 * into the embedded Scene scrolls it on-screen.
 */
@Composable
internal fun TvEmbeddedScrollScreen() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 48.dp, vertical = 27.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(text = "Embedded in a scroll", style = MaterialTheme.typography.headlineMedium)

        repeat(ROWS_ABOVE) { FillerRow("Above ${it + 1}") }

        AirshipEmbeddedView(
            embeddedId = EMBEDDED_ID,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("No \"$EMBEDDED_ID\" content for this channel") }
        )

        repeat(ROWS_BELOW) { FillerRow("Below ${it + 1}") }
    }
}

@Composable
private fun FillerRow(title: String) {
    ListItem(
        selected = false,
        onClick = {},
        headlineContent = { Text(title) }
    )
}
