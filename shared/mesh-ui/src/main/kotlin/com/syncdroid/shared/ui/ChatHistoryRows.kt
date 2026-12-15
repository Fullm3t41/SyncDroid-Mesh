package com.syncdroid.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.ZoneId

/**
 * The row above the last 30 days of chat. It is a plain button rather than a gesture so it works
 * with touch, a mouse, a keyboard, and a handheld's d-pad or stick alike.
 */
@Composable
fun ChatEarlierRow(item: ChatTimelineItem.Earlier, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Surface(
            onClick = onToggle,
            modifier = Modifier.widthIn(max = 460.dp).semantics {
                stateDescription = if (item.open) "Earlier messages shown" else "Earlier messages hidden"
            },
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(if (item.open) Icons.Rounded.ExpandLess else Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(20.dp))
                Column {
                    Text(
                        if (item.open) "Hide earlier messages"
                        else "Show ${if (item.count == 1) "1 earlier message" else "${item.count} earlier messages"}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        chatMonthRange(item.firstMillis, item.lastMillis, ZoneId.systemDefault()),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

/** Heads one calendar year of older messages; selecting it opens or closes the year. */
@Composable
fun ChatYearRow(item: ChatTimelineItem.Year, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onToggle,
        modifier = modifier.fillMaxWidth().semantics {
            stateDescription = if (item.open) "Open" else "Closed"
        },
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("${item.year}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(chatMessageCount(item.count), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Icon(
                if (item.open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (item.open) "Close ${item.year}" else "Open ${item.year}",
            )
        }
    }
}

/** A labelled rule between groups of messages: a month, or the start of the last 30 days. */
@Composable
fun ChatDivider(label: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** Shows one non-message row of the chat timeline. */
@Composable
fun ChatHistoryRow(
    item: ChatTimelineItem<*>,
    onToggleEarlier: () -> Unit,
    onToggleYear: (Int) -> Unit,
) {
    when (item) {
        is ChatTimelineItem.Earlier -> ChatEarlierRow(item, onToggleEarlier)
        is ChatTimelineItem.Year -> ChatYearRow(item, { onToggleYear(item.year) })
        is ChatTimelineItem.Month -> ChatDivider(chatMonthName(item.month))
        ChatTimelineItem.Recent -> ChatDivider("Last 30 days")
        is ChatTimelineItem.Message<*> -> Unit
    }
}
