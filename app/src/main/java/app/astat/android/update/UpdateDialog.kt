package app.astat.android.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.astat.android.ui.components.FrostedCard
import app.astat.android.ui.theme.GolosFamily
import app.astat.android.ui.theme.LocalRelayColors
import app.astat.android.ui.theme.UnboundedFamily

@Composable
fun UpdateDialog(state: UpdateState) {
    if (state !is UpdateState.Available &&
        state !is UpdateState.Downloading &&
        state !is UpdateState.Installing &&
        state !is UpdateState.Failed
    ) return
    val colors = LocalRelayColors.current
    val context = LocalContext.current
    val dismissable = state is UpdateState.Failed || state is UpdateState.Available

    Dialog(
        onDismissRequest = { if (dismissable) AppUpdater.dismiss() },
        properties = DialogProperties(
            dismissOnBackPress = dismissable,
            dismissOnClickOutside = false,
        ),
    ) {
        FrostedCard(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            radius = 24.dp,
            isModal = true,
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Обновление ${app.astat.android.core.AppBrand.NAME}",
                    fontFamily = UnboundedFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = colors.text1,
                )
                when (state) {
                    is UpdateState.Available -> {
                        val sizeMb = if (state.info.size > 0) {
                            String.format(java.util.Locale.US, " (~%.1f МБ)", state.info.size / (1024.0 * 1024.0))
                        } else ""
                        val netNote = if (state.isMetered) {
                            " Сейчас используется мобильная / лимитная сеть — подтвердите загрузку."
                        } else ""
                        Text(
                            "Доступна версия v${state.info.version}$sizeMb.$netNote",
                            fontFamily = GolosFamily,
                            fontSize = 13.sp,
                            color = colors.text2,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End),
                        ) {
                            TextButton(onClick = { AppUpdater.dismiss() }, shape = RoundedCornerShape(8.dp)) {
                                Text("Позже", color = colors.text2, maxLines = 1)
                            }
                            Button(
                                onClick = { AppUpdater.confirmDownload(context) },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = colors.onAccent,
                                ),
                            ) {
                                Text("Скачать", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    is UpdateState.Downloading -> {
                        Text(
                            "Загружается версия ${state.version}… ${(state.progress * 100).toInt()}%",
                            fontFamily = GolosFamily,
                            fontSize = 13.sp,
                            color = colors.text2,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        LinearProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier.fillMaxWidth(),
                            color = colors.accent,
                            trackColor = colors.control,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = { AppUpdater.cancelDownload() },
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text("Отмена", color = colors.text2, maxLines = 1)
                            }
                        }
                    }
                    is UpdateState.Installing -> {
                        Text(
                            "Версия ${state.version} загружена. Подтвердите установку в системном окне — приложение обновится и перезапустится.",
                            fontFamily = GolosFamily, fontSize = 13.sp, color = colors.text2,
                        )
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = colors.accent,
                            trackColor = colors.control,
                        )
                    }
                    is UpdateState.Failed -> {
                        Text(state.message, fontFamily = GolosFamily, fontSize = 13.sp, color = colors.text2)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End),
                        ) {
                            TextButton(onClick = { AppUpdater.dismiss() }, shape = RoundedCornerShape(8.dp)) {
                                Text("Позже", color = colors.text2, maxLines = 1)
                            }
                            if (state.needsInstallPermission) {
                                TextButton(
                                    onClick = { AppUpdater.openInstallPermissionSettings(context) },
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Text("Разрешить", color = colors.accent, maxLines = 1)
                                }
                            }
                            Button(
                                onClick = { AppUpdater.retry(context) },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = colors.onAccent,
                                ),
                            ) {
                                Text("Повторить", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}
