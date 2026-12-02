package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.R

/** 即时系统状态；null 表示未知，不进入偏好、备份或设备设置。 */
internal data class WatchPowerSnapshot(val batteryPercent: Int? = null, val powerSaveMode: Boolean? = null)

internal val LocalWatchPowerSnapshot = compositionLocalOf { WatchPowerSnapshot() }

@Composable
internal fun watchBatteryLevelText(snapshot: WatchPowerSnapshot): String = snapshot.batteryPercent?.let {
    stringResource(R.string.watch_power_percent, it)
} ?: stringResource(R.string.watch_power_unknown)

@Composable
internal fun watchPowerSaveValueText(snapshot: WatchPowerSnapshot): String = stringResource(when (snapshot.powerSaveMode) {
    true -> R.string.watch_power_on
    false -> R.string.watch_power_off
    null -> R.string.watch_power_unknown
})

@Composable
internal fun watchPowerSaveStatusText(snapshot: WatchPowerSnapshot): String =
    stringResource(R.string.watch_power_mode_status, watchPowerSaveValueText(snapshot))

@Composable
internal fun WatchPowerStatus(snapshot: WatchPowerSnapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WatchSectionTitle(stringResource(R.string.watch_power_battery))
        WatchText(watchBatteryLevelText(snapshot), primary = true)
        WatchSectionTitle(stringResource(R.string.watch_power_mode))
        WatchText(watchPowerSaveValueText(snapshot), primary = true)
        WatchText(stringResource(R.string.watch_power_system_help))
    }
}
