package com.akvalentine.bigalarm.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akvalentine.bigalarm.core.LinkState
import com.akvalentine.bigalarm.phone.PhoneGraph
import com.akvalentine.bigalarm.phone.logic.RequirementRow
import com.akvalentine.bigalarm.phone.logic.Requirements

/**
 * What ringing on this phone needs from Android, one row per requirement ([Requirements]): met,
 * or not met with what that costs and a button to the right system screen. Then the limits no
 * setting changes: nothing rings before the first unlock after a restart, and Do Not Disturb is
 * Android's to decide. The state is read again each time the app comes to the front.
 */
@Composable
fun StatusScreen(graph: PhoneGraph, actions: SystemActions, onBack: () -> Unit) {
    val snapshot by graph.system.collectAsState()
    Scaffold(containerColor = Color.Black) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag(Tags.STATUS),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onBack, modifier = Modifier.heightIn(min = MinTouch).testTag(Tags.BACK)) { Text("Back") }
                Text(
                    "Ringing status",
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )
            }
            Text(
                "What alarms on this phone need from Android. Anything not allowed has a button to the screen that allows it.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (row in Requirements.rows(snapshot)) RequirementCard(row) { actions.fix(row.requirement) }

            SectionTitle("After a restart")
            Text(
                Texts.BEFORE_UNLOCK,
                modifier = Modifier.testTag(Tags.BEFORE_UNLOCK),
                style = MaterialTheme.typography.bodyLarge,
                color = Yellow,
                fontWeight = FontWeight.Bold,
            )
            SectionTitle("Do Not Disturb")
            Text(Texts.DND, style = MaterialTheme.typography.bodyLarge, color = Color.White)
            SectionTitle("The watch")
            val sync = rememberSyncView(graph)
            Text(
                syncTitle(sync, LocalIs24Hour.current),
                modifier = Modifier.fillMaxWidth().testTag(Tags.STATUS_SYNC),
                style = MaterialTheme.typography.bodyLarge,
                color = if (sync.state == LinkState.Connected || sync.state == LinkState.Off) Color.White else Yellow,
                fontWeight = FontWeight.Bold,
            )
            Text(Texts.SYNC_LIMITS, style = MaterialTheme.typography.bodyLarge, color = Color.White)
        }
    }
}

@Composable
private fun RequirementCard(row: RequirementRow, onFix: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(14.dp)
            .testTag(Tags.STATUS_ROW + row.requirement.name),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            (if (row.ok) "OK  " else "!  ") + row.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (row.ok) Color.White else Yellow,
        )
        Text(row.detail, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        row.fix?.let { label ->
            Button(
                onClick = onFix,
                modifier = Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(Tags.STATUS_FIX + row.requirement.name),
            ) { Text(label) }
        }
    }
}
