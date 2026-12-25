package com.akvalentine.bigalarm.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Says, in plain words at the top of the list, that this build does not ring. Part A of the phone
 * app registers nothing with the system (see `logic/NotScheduling.kt`). Part B, which makes the
 * phone ring, removes this banner and its one call in `AlarmListScreen`.
 */
@Composable
fun NotRingingBanner(modifier: Modifier = Modifier) {
    Text(
        Texts.BANNER,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Yellow)
            .padding(14.dp)
            .testTag(Tags.BANNER),
        color = Color.Black,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
    )
}
