package github.johron.grieg

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ServerConnectionForm(state: MusicState, controller: MusicController) {
    var url by remember { mutableStateOf(state.account?.url.orEmpty()) }
    var username by remember { mutableStateOf(state.account?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    val enabled = state.ready && !state.busy && state.downloadId == null &&
        url.isNotBlank() && username.isNotBlank() && password.isNotEmpty()
    fun connect() { if (enabled) controller.connect(url, username, password) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(url, { url = it }, label = { Text("Server URL") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
        OutlinedTextField(username, { username = it }, label = { Text("Username") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
        OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { connect() }), modifier = Modifier.fillMaxWidth())
        Button(onClick = ::connect, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(if (state.busy) "Connecting…" else "Connect")
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.notice?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
    }
}
