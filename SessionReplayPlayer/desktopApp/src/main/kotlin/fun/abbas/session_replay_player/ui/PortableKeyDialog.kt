package `fun`.abbas.session_replay_player.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Masked portable access key prompt. Does not persist the key or read the system clipboard itself.
 */
@Composable
fun PortableKeyDialog(
    fileName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var keyText by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Encrypted replay") },
        text = {
            Column {
                Text("Enter the portable access key for $fileName")
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = keyText,
                    onValueChange = { keyText = it.trim() },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("Access key") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(PlayerUiTags.PORTABLE_KEY_FIELD),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(keyText) },
                enabled = keyText.length == 43,
                modifier = Modifier.testTag(PlayerUiTags.PORTABLE_KEY_CONFIRM),
            ) {
                Text("Unlock")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(PlayerUiTags.PORTABLE_KEY_CANCEL),
            ) {
                Text("Cancel")
            }
        },
    )
}
