package com.saker.bresys.core.notify

import android.Manifest
import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/**
 * O que o app consegue checar e o que ele so consegue abrir.
 *
 * A MIUI 14 esconde tres chaves que decidem se o lembrete vai existir amanha, e
 * nenhuma delas tem API de leitura: autostart, economia de bateria sem restricao e
 * travar o app nos recentes. Para essas tres o app abre a tela certa e explica o
 * efeito, nada mais. Fingir um estado que nao da para medir seria pior que admitir
 * que nao da.
 *
 * Toda intent de fabricante pode nao existir no aparelho, por isso cada abertura
 * cai na tela geral de configuracoes do app quando falha.
 */
object MiuiSetup {

  // ---- O que e verificavel por API ----

  fun notificationsGranted(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    } else {
      NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

  fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val power = context.getSystemService(PowerManager::class.java) ?: return false
    return power.isIgnoringBatteryOptimizations(context.packageName)
  }

  /** O modulo nao usa alarme exato, mas saber se ele esta liberado ajuda no diagnostico. */
  fun exactAlarmsAllowed(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    val alarms = context.getSystemService(AlarmManager::class.java) ?: return false
    return alarms.canScheduleExactAlarms()
  }

  // ---- O que so da para abrir ----

  fun openAutostart(context: Context) = start(
    context,
    Intent().setComponent(
      ComponentName(
        "com.miui.securitycenter",
        "com.miui.permcenter.autostart.AutoStartManagementActivity",
      ),
    ),
    Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
  )

  fun openBatterySaver(context: Context) = start(
    context,
    Intent()
      .setComponent(
        ComponentName(
          "com.miui.powerkeeper",
          "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
        ),
      )
      .putExtra("package_name", context.packageName)
      .putExtra("package_label", context.applicationInfo.loadLabel(context.packageManager)),
    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
  )

  fun openIgnoreBatteryOptimizations(context: Context) = start(
    context,
    Intent(
      Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
      Uri.fromParts("package", context.packageName, null),
    ),
    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
  )

  fun openChannelSettings(context: Context, channelId: String) = start(
    context,
    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
      .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
      .putExtra(Settings.EXTRA_CHANNEL_ID, channelId),
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
      .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
  )

  fun openNotificationSettings(context: Context) = start(
    context,
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
      .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
  )

  fun openExactAlarmSettings(context: Context) = start(
    context,
    Intent(
      "android.settings.REQUEST_SCHEDULE_EXACT_ALARM",
      Uri.fromParts("package", context.packageName, null),
    ),
  )

  /** Travar nos recentes se faz na propria lista de recentes, nao em tela de configuracao. */
  fun openAppSettings(context: Context) = start(context)

  private fun start(context: Context, vararg candidates: Intent) {
    val fallback = Intent(
      Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
      Uri.fromParts("package", context.packageName, null),
    )
    for (intent in candidates.asList() + fallback) {
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      try {
        context.startActivity(intent)
        return
      } catch (_: ActivityNotFoundException) {
        continue
      } catch (_: SecurityException) {
        continue
      }
    }
  }
}
