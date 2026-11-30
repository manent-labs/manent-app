// SPDX-License-Identifier: MIT

package it.manentlabs.app.selfvoice.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import it.manentlabs.app.R
import it.manentlabs.app.gateway.SelfVoiceStatus
import it.manentlabs.app.ui.theme.Fine
import it.manentlabs.app.ui.theme.Hairline
import it.manentlabs.app.ui.theme.Manent
import it.manentlabs.app.ui.theme.SecondaryButton
import it.manentlabs.app.ui.theme.StatusLine

/** The user's voice under the Omnesis section on Home: its state and the way to the voice screen. */
@Composable
fun SelfVoiceRow(status: SelfVoiceStatus, onOpen: () -> Unit) {
    Hairline()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val (word, tone) = SelfVoiceState.of(status)
        StatusLine(stringResource(word), tone)
        Text(stringResource(R.string.self_voice_home_title), style = MaterialTheme.typography.titleMedium, color = Manent.colors.ink)
        Fine(stringResource(R.string.self_voice_home_hint))
    }
    SecondaryButton(stringResource(R.string.self_voice_open), onOpen)
}
