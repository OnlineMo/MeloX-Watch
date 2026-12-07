package io.github.onlinemo.meloxwatch.companion.ui

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.content.Intent
import io.github.onlinemo.meloxwatch.companion.bluetoothlyrics.BluetoothLyricsReceiverActivity
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.companion.MeloXCompanionApplication
import io.github.onlinemo.meloxwatch.companion.ui.about.CompanionLicensesViewModel

class CompanionActivity : ComponentActivity() {
    private lateinit var model: CompanionViewModel
    private lateinit var licenses: CompanionLicensesViewModel
    private val selectAudio = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ticket = model.pickerTicket(CompanionPickerKind.AUDIO)
        if (ticket != null) model.pickerReturned(ticket, uri) else if (uri != null) model.pickerUnavailable()
    }
    private val selectIcon = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ticket = model.pickerTicket(CompanionPickerKind.ICON)
        if (ticket != null) model.pickerReturned(ticket, uri) else if (uri != null) model.pickerUnavailable()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as MeloXCompanionApplication
        val provider = ViewModelProvider(this, viewModelFactory {
            initializer { CompanionViewModel(app.documents, app.transfer) }
            initializer { CompanionLicensesViewModel(app.licenses) }
        })
        model = provider[CompanionViewModel::class.java]
        licenses = provider[CompanionLicensesViewModel::class.java]
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(CompanionInk.background.toArgb(), android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.light(CompanionInk.background.toArgb(), android.graphics.Color.BLACK),
        )
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val licenseState by licenses.state.collectAsStateWithLifecycle()
            CompanionUi(state, model, licenseState, licenses, onExit = ::finish, selectAudio = {
                model.requestAudioPicker()?.let { ticket ->
                    try { selectAudio.launch(arrayOf("audio/*")) }
                    catch (_: ActivityNotFoundException) { model.pickerLaunchFailed(ticket) }
                    catch (_: SecurityException) { model.pickerLaunchFailed(ticket) }
                }
            }, onBluetoothLyrics = {
                startActivity(Intent(this, BluetoothLyricsReceiverActivity::class.java))
            }, selectIcon = { role, licenseName, licenseText, editor, ui ->
                model.requestIconPicker(role, licenseName, licenseText, editor, ui)?.let { ticket ->
                    try { selectIcon.launch(arrayOf("image/*")) }
                    catch (_: ActivityNotFoundException) { model.pickerLaunchFailed(ticket) }
                    catch (_: SecurityException) { model.pickerLaunchFailed(ticket) }
                }
            })
        }
    }

    override fun onStop() {
        if (::licenses.isInitialized) licenses.background()
        if (::model.isInitialized) model.background()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        if (::licenses.isInitialized) licenses.foreground()
        if (::model.isInitialized) model.foreground()
    }
}
