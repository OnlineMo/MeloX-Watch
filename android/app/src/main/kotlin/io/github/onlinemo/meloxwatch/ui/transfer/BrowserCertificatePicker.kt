package io.github.onlinemo.meloxwatch.ui.transfer

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** Only a launch ticket survives recreation; the returned directory stays in local memory. */
@Composable
internal fun rememberBrowserCertificatePicker(model: WatchTransferViewModel): (String) -> Unit {
    var launchToken by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uri = data?.data?.takeIf { result.resultCode == Activity.RESULT_OK && (data.clipData?.itemCount ?: 0) <= 1 }
        val token = launchToken
        launchToken = null
        model.certificateDestinationReturned(token, uri, data?.flags ?: 0)
    }
    LaunchedEffect(model, launchToken) { model.retainCertificatePicker(launchToken) }
    return remember(model, launcher) {
        { token: String ->
            if (launchToken == null && model.certificatePickerLaunched(token)) {
                launchToken = token
                try { launcher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) }
                catch (_: ActivityNotFoundException) { launchToken = null; model.certificatePickerUnavailable(token) }
                catch (_: SecurityException) { launchToken = null; model.certificatePickerUnavailable(token) }
            }
        }
    }
}
