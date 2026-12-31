package com.suzhou.bussentinel.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.suzhou.bussentinel.data.AppReleaseInfo
import com.suzhou.bussentinel.data.AppUpdateChecker
import java.io.File
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.domain.model.departureEnabled
import com.suzhou.bussentinel.rear.RearPanel
import com.suzhou.bussentinel.service.NotificationHelper
import com.suzhou.bussentinel.ui.MainViewModel
import com.suzhou.bussentinel.ui.Page

enum class PermissionKind(val title: String, val usage: String) {
    NOTIFICATION("通知权限", "显示盯车、出门和到站卡片"),
    BATTERY("忽略电池优化", "减少息屏后系统中断盯车"),
    OVERLAY("悬浮窗", "在其他应用上方显示微胶囊")
}

fun permissionStatus(context: Context, rules: List<SubscriptionEntity>): Map<PermissionKind, Boolean> {
    val manager = context.getSystemService(NotificationManager::class.java)
    val channels = buildSet {
        add(NotificationHelper.ONGOING)
        for (rule in rules) {
            if (rule.departureEnabled) add(NotificationHelper.DEPARTURE)
            if (rule.alertType != "OFF") add(NotificationHelper.ALERT)
        }
    }
    val notifications = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context,
            Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        channels.none {
            manager.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE
        }
    return mapOf(
        PermissionKind.NOTIFICATION to notifications,
        PermissionKind.BATTERY to context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName),
        PermissionKind.OVERLAY to Settings.canDrawOverlays(context)
    )
}

@SuppressLint("BatteryLife")
fun openPermission(context: Context, kind: PermissionKind? = null) {
    val app = Uri.fromParts("package", context.packageName, null)
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)
    val target = when (kind) {
        PermissionKind.NOTIFICATION -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        PermissionKind.BATTERY -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app)
        PermissionKind.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, app)
        null -> details
    }
    for (intent in listOf(target, details)) {
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
    Toast.makeText(context, "请在系统设置中找到苏州盯车哨兵", Toast.LENGTH_LONG).show()
}

@Composable
fun PermissionCheckScreen(
    vm: MainViewModel, permissions: Map<PermissionKind, Boolean>, panel: RearPanel?,
    prefs: UserPrefs, request: (PermissionKind) -> Unit
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Column {
        Header("防杀后台权限体检", vm::back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val count = permissions.values.count { it }
            val total = permissions.size
            val islandEnabled = PermissionKind.OVERLAY in permissions
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.primaryContainer) {
                Column(Modifier.padding(18.dp)) {
                    Text(if (count == total) "$total 项权限已开启" else "已开启 $count / $total 项权限",
                        style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer)
                    Spacer(Modifier.height(6.dp))
                    Hint(if (!prefs.foregroundEnabled) "前台服务已关闭，定时盯车和提醒已暂停。"
                    else if (count == total) "定时盯车和到站提醒所需权限已开启。" else
                        "请检查以下权限，减少盯车中断。", color = colors.onPrimaryContainer)
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { count.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                }
            }
            BackgroundControls(vm, prefs)
            SurfaceCard {
                permissions.keys.forEachIndexed { index, kind ->
                    if (index != 0) HorizontalDivider(color = colors.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(kind.title, style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(3.dp))
                            Hint(kind.usage)
                        }
                        if (permissions[kind] == true) {
                            Icon(Icons.Default.Check, null, Modifier.size(20.dp), tint = colors.secondary)
                            Text(" 已开启", style = MaterialTheme.typography.bodyMedium, color = colors.secondary)
                        } else {
                            TextButton({ request(kind) }) { Text("去开启") }
                        }
                    }
                }
            }
            SurfaceCard(onClick = { vm.navigate(Page.ISLAND) }) {
                Heading("前摄灵动岛")
                Hint(if (islandEnabled) "可关闭灵动岛，或调整位置和镜头留白。"
                    else "灵动岛已关闭，无需悬浮窗权限。通知和背屏仍可使用。")
                Text("设置前摄灵动岛", modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
                    style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
            SurfaceCard {
                Heading("国产手机额外设置")
                Hint("小米、华为、OPPO、vivo、荣耀等机型，请在应用管理中打开「允许自启动」和「后台弹出界面」，把后台耗电管理设为「无限制」。")
                Spacer(Modifier.height(10.dp))
                Hint("小米 17 / 18 系列如配备背屏，请在系统设置中开启妙享背屏。")
                TextButton({ vm.navigate(Page.REAR) }) {
                    Text(if (panel == null) "查看背屏设置" else "设置已识别的背屏")
                }
                OutlinedButton({ openPermission(context) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("打开本应用系统详情页", fontWeight = FontWeight.Medium)
                }
            }
            BackupRestoreCard(vm)
            AppUpdateCard(vm)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun BackupRestoreCard(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showPasteDialog by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var autoFilledFromClipboard by remember { mutableStateOf(false) }
    var showCopyGuide by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val json = vm.exportBackupJson()
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                } ?: error("无法写入文件")
            }.onSuccess {
                vm.notices.trySend("订阅配置已导出为文件")
            }.onFailure {
                vm.notices.trySend("导出失败，请重试")
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("无法读取文件")
            }.onSuccess { text ->
                vm.importBackupJson(text)
            }.onFailure {
                vm.notices.trySend("读取备份文件失败")
            }
        }
    }

    SurfaceCard {
        Heading("订阅备份与恢复")
        Hint("一键复制全部订阅配置，发送到微信「文件传输助手」或备忘录保存；换机后复制内容点「粘贴恢复」即可秒恢复。")
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    scope.launch {
                        runCatching {
                            val json = vm.exportBackupJson()
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("苏州盯车哨兵订阅备份", json))
                        }.onSuccess {
                            showCopyGuide = true
                        }.onFailure {
                            vm.notices.trySend("复制备份失败，请重试")
                        }
                    }
                },
                modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) { Text("复制备份") }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        runCatching {
                            val json = vm.exportBackupJson()
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "苏州盯车哨兵订阅备份")
                                putExtra(Intent.EXTRA_TEXT, json)
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "发送订阅备份到聊天或备忘录"))
                        }.onFailure {
                            vm.notices.trySend("无法调起分享面板")
                        }
                    }
                },
                modifier = Modifier.heightIn(min = 46.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) { Text("发给好友") }
            FilledTonalButton(
                onClick = {
                    val clip = context.getSystemService(ClipboardManager::class.java)
                        ?.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    val looksLikeBackup = clip.contains("\"subscriptions\"") && clip.contains("{")
                    pasteText = if (looksLikeBackup) clip else ""
                    autoFilledFromClipboard = looksLikeBackup
                    showPasteDialog = true
                },
                modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) { Text("粘贴恢复") }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { exportLauncher.launch("suzhou-bus-sentinel-backup.json") }) {
                Text("导出文件", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }) {
                Text("从文件导入", style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (showCopyGuide) {
        AlertDialog(
            onDismissRequest = { showCopyGuide = false },
            modifier = Modifier.privateInOverview(),
            title = { Text("备份内容已复制") },
            text = {
                Text("全部订阅规则、同站备选线路与默认下车站已复制到剪贴板。\n\n建议立即粘贴发送到微信「文件传输助手」、备忘录或收藏保存。以后换机或重装时，复制那条消息再点「粘贴恢复」即可！")
            },
            confirmButton = {
                TextButton(onClick = { showCopyGuide = false }) { Text("知道了") }
            },
        )
    }

    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            modifier = Modifier.privateInOverview(),
            title = { Text("粘贴恢复订阅") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Hint(
                        if (autoFilledFromClipboard) "已自动识别并填入剪贴板中的备份内容，点确认即可导入。"
                        else "请粘贴之前保存在聊天记录或备忘录里的备份文本（支持包含前后多余文字）。"
                    )
                    OutlinedTextField(
                        value = pasteText,
                        onValueChange = { pasteText = it; autoFilledFromClipboard = false },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp),
                        placeholder = { Text("在此粘贴备份内容…") },
                        trailingIcon = if (pasteText.isNotEmpty()) {
                            {
                                TextButton(onClick = { pasteText = ""; autoFilledFromClipboard = false }) {
                                    Text("清空", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        } else null,
                        shape = MaterialTheme.shapes.medium,
                        maxLines = 8,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pasteText.isNotBlank(),
                    onClick = {
                        val content = pasteText
                        showPasteDialog = false
                        vm.importBackupJson(content)
                    },
                ) { Text("确认恢复") }
            },
            dismissButton = {
                TextButton(onClick = { showPasteDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
internal fun StartupUpdateDialog(
    info: AppReleaseInfo,
    onDismiss: () -> Unit,
    onIgnore: () -> Unit,
    onNotice: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val currentVersion = remember { AppUpdateChecker.currentVersionName(context) }
    val sizeLabel = remember(info.apkSizeBytes) {
        if (info.apkSizeBytes > 0L) "%.2f MB".format(java.util.Locale.ROOT, info.apkSizeBytes / 1048576.0) else ""
    }

    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        modifier = Modifier.privateInOverview(),
        shape = MaterialTheme.shapes.large,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("发现新版本", style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = "v$currentVersion → v${info.versionName}",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    if (sizeLabel.isNotEmpty()) {
                        Hint(sizeLabel)
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(info.title, style = MaterialTheme.typography.titleSmall)
                if (info.notes.isNotBlank()) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = info.notes.take(600),
                            modifier = Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (downloading) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Hint("正在下载并校验安装包 ${(progress * 100).toInt()}%…")
                }
                errorText?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            val readyApk = downloadedApk
            TextButton(
                enabled = !downloading && (readyApk != null || !info.apkDownloadUrl.isNullOrBlank()),
                onClick = {
                    if (readyApk != null && readyApk.exists()) {
                        if (!AppUpdateChecker.canInstallPackages(context)) {
                            onNotice("请先允许本应用安装更新包，返回后再点安装")
                            AppUpdateChecker.openInstallPermissionSettings(context)
                        } else if (!AppUpdateChecker.installApk(context, readyApk)) {
                            errorText = "调起系统安装器失败，可点浏览器下载"
                        }
                    } else {
                        downloading = true
                        errorText = null
                        progress = 0f
                        scope.launch {
                            runCatching {
                                AppUpdateChecker.downloadApk(context, info) { p -> progress = p }
                            }.onSuccess { file ->
                                downloadedApk = file
                                if (!AppUpdateChecker.canInstallPackages(context)) {
                                    onNotice("下载完成，请允许安装未知来源应用后点击安装")
                                    AppUpdateChecker.openInstallPermissionSettings(context)
                                } else {
                                    AppUpdateChecker.installApk(context, file)
                                }
                            }.onFailure { err ->
                                errorText = err.message ?: "下载失败，请检查网络后重试"
                            }
                            downloading = false
                        }
                    }
                },
            ) {
                Text(
                    when {
                        downloading -> "下载中…"
                        readyApk != null -> "立即安装"
                        else -> "立即更新"
                    }
                )
            }
        },
        dismissButton = {
            Row {
                if (!downloading) {
                    TextButton(onClick = onIgnore) { Text("忽略此版") }
                    TextButton(onClick = onDismiss) { Text("稍后再说") }
                }
            }
        },
    )
}

@Composable
private fun AppUpdateCard(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentVersion = remember { AppUpdateChecker.currentVersionName(context) }
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var release by remember { mutableStateOf<AppReleaseInfo?>(null) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var statusText by remember { mutableStateOf("当前版本 v$currentVersion") }

    SurfaceCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Heading("应用版本与更新")
                Hint(statusText, Modifier.padding(top = 2.dp))
            }
            OutlinedButton(
                enabled = !checking && !downloading,
                onClick = {
                    checking = true
                    statusText = "正在检查 GitHub 最新版本…"
                    scope.launch {
                        runCatching { AppUpdateChecker.checkLatest() }
                            .onSuccess { latest ->
                                release = latest
                                downloadedApk = null
                                val hasNew = AppUpdateChecker.compareVersions(currentVersion, latest.versionName) < 0
                                statusText = if (hasNew) "发现新版本 v${latest.versionName}" else "已是最新版本 (v$currentVersion)"
                            }
                            .onFailure {
                                statusText = "检查更新失败，请检查网络或稍后重试"
                            }
                        checking = false
                    }
                },
            ) {
                Text(if (checking) "检查中…" else "检查更新")
            }
        }

        val info = release
        if (info != null && AppUpdateChecker.compareVersions(currentVersion, info.versionName) < 0) {
            Spacer(Modifier.height(10.dp))
            Text(info.title, style = MaterialTheme.typography.titleSmall)
            if (info.notes.isNotBlank()) {
                Hint(info.notes.take(280), Modifier.padding(top = 4.dp))
            }
            if (downloading) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
                Hint("正在下载安装包 ${(progress * 100).toInt()}%…", Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val readyApk = downloadedApk
                Button(
                    enabled = !downloading && (readyApk != null || !info.apkDownloadUrl.isNullOrBlank()),
                    modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                    onClick = {
                        if (readyApk != null && readyApk.exists()) {
                            if (!AppUpdateChecker.canInstallPackages(context)) {
                                vm.notices.trySend("请先允许本应用安装更新包，返回后再点安装")
                                AppUpdateChecker.openInstallPermissionSettings(context)
                            } else if (!AppUpdateChecker.installApk(context, readyApk)) {
                                vm.notices.trySend("调起系统安装器失败，请尝试浏览器下载")
                            }
                        } else {
                            downloading = true
                            progress = 0f
                            scope.launch {
                                runCatching {
                                    AppUpdateChecker.downloadApk(context, info) { p -> progress = p }
                                }.onSuccess { file ->
                                    downloadedApk = file
                                    statusText = "安装包已下载完成，准备安装 v${info.versionName}"
                                    if (!AppUpdateChecker.canInstallPackages(context)) {
                                        vm.notices.trySend("下载完成，请允许安装未知来源应用后点击安装")
                                        AppUpdateChecker.openInstallPermissionSettings(context)
                                    } else {
                                        AppUpdateChecker.installApk(context, file)
                                    }
                                }.onFailure {
                                    statusText = "下载失败，可点右侧前往浏览器下载"
                                    vm.notices.trySend("下载更新失败，请检查网络")
                                }
                                downloading = false
                            }
                        }
                    },
                ) {
                    Text(
                        when {
                            downloading -> "下载中…"
                            readyApk != null -> "立即安装"
                            else -> "下载并更新"
                        }
                    )
                }
                OutlinedButton(
                    modifier = Modifier.heightIn(min = 46.dp),
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl)))
                        }
                    },
                ) { Text("发布页") }
            }
        }
    }
}
