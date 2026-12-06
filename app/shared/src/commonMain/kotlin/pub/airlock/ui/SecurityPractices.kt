@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package pub.airlock.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import pub.airlock.resources.*

/** Available offline, using the same resources and sheet on Android and iOS. */
@Composable
internal fun SecurityPracticesSheet(onDismiss: () -> Unit) {
    val uri = LocalUriHandler.current
    val practices =
        listOf(
            Res.string.security_backup_title to Res.string.security_backup_body,
            Res.string.security_verify_title to Res.string.security_verify_body,
            Res.string.security_test_title to Res.string.security_test_body,
            Res.string.security_pin_title to Res.string.security_pin_body,
            Res.string.security_updates_title to Res.string.security_updates_body,
            Res.string.security_pairing_title to Res.string.security_pairing_body,
            Res.string.security_privacy_title to Res.string.security_privacy_body,
            Res.string.security_recovery_title to Res.string.security_recovery_body,
        )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("security-practices-sheet"),
    ) {
        PageTitle(stringResource(Res.string.settings_security), close = onDismiss)
        Column(
            Modifier.weight(1f, false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(Res.string.security_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            practices.forEach { (title, body) ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
                }
            }
            HorizontalDivider()
            Text(
                stringResource(Res.string.security_sources),
                style = MaterialTheme.typography.labelLarge,
            )
            TextButton(
                onClick = {
                    uri.openUri(
                        "https://trezor.io/blog/security/best-practices-for-securing-your-wallet-backup"
                    )
                }
            ) {
                Text("Trezor · trezor.io")
            }
            TextButton(
                onClick = {
                    uri.openUri(
                        "https://www.ledger.com/academy/hardwarewallet/best-practices-when-using-a-hardware-wallet"
                    )
                }
            ) {
                Text("Ledger · ledger.com")
            }
            Spacer(Modifier.height(8.dp))
        }
        TextButton(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(stringResource(Res.string.security_close))
        }
    }
}
