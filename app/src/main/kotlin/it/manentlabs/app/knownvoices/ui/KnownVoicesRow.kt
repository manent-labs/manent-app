// SPDX-License-Identifier: MIT

package it.manentlabs.app.knownvoices.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import it.manentlabs.app.R
import it.manentlabs.app.gateway.KnownVoicesStatus
import it.manentlabs.app.ui.theme.Fine
import it.manentlabs.app.ui.theme.Hairline
import it.manentlabs.app.ui.theme.Manent
import it.manentlabs.app.ui.theme.SecondaryButton
import it.manentlabs.app.ui.theme.StatusLine

/** Other people's voices under the Omnesis section on Home: their state and the way to the voices screen. */
@Composable
fun KnownVoicesRow(status: KnownVoicesStatus, onOpen: () -> Unit) {
    Hairline()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val (label, tone) = KnownVoicesState.of(status)
        StatusLine(label, tone)
        Text(stringResource(R.string.known_voices_home_title), style = MaterialTheme.typography.titleMedium, color = Manent.colors.ink)
        Fine(stringResource(R.string.known_voices_home_hint))
    }
    SecondaryButton(stringResource(R.string.known_voices_open), onOpen)
}
