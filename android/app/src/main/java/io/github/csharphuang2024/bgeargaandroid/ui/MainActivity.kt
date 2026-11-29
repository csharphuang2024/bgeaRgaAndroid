package io.github.csharphuang2024.bgeargaandroid.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import io.github.csharphuang2024.bgeargaandroid.data.AppSettings
import io.github.csharphuang2024.bgeargaandroid.service.McpService

class MainActivity : ComponentActivity() {

    companion object {
        /** adb shell am start ... --ez selftest true 触发 BGE 自检 */
        const val EXTRA_SELF_TEST = "selftest"
        /** --ez gentest true 触发本地生成自检（缺模型时自动下载） */
        const val EXTRA_GEN_TEST = "gentest"
        /** --ez dlmodel true 触发默认模型下载自检 */
        const val EXTRA_DOWNLOAD_TEST = "dlmodel"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AppSettings(this).mcpEnabled) McpService.start(this)
        val selfTest = intent?.getBooleanExtra(EXTRA_SELF_TEST, false) == true
        val genTest = intent?.getBooleanExtra(EXTRA_GEN_TEST, false) == true
        val dlTest = intent?.getBooleanExtra(EXTRA_DOWNLOAD_TEST, false) == true
        setContent {
            BgeRgaTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    AppRoot(selfTest = selfTest, genTest = genTest, dlTest = dlTest)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(selfTest: Boolean = false, genTest: Boolean = false, dlTest: Boolean = false) {
    val context = LocalContext.current
    val controller = remember { AppController(context) }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        controller.initialize()
        if (selfTest) controller.runSelfTest()
        if (genTest) controller.runGenerationSelfTest()
        if (dlTest) controller.runDownloadSelfTest()
    }
    LaunchedEffect(tab) {
        if (tab == 0 && controller.ready) {
            controller.refreshDocuments(controller.documentsPage.page, controller.documentQuery)
        }
    }

    val preview = controller.preview
    if (preview != null) {
        BackHandler { controller.closePreview() }
        PreviewScreen(controller, scope, preview)
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("本地知识库", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "BGE + sqlite-vec + llama.cpp · 全离线",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { showSettings = true }) { Text("设置") }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Text("库") },
                    label = { Text("知识文档") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Text("问") },
                    label = { Text("知识问答") },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            StatusBanner(controller) { scope.launch { controller.initialize() } }
            if (controller.busy) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                when (tab) {
                    0 -> LibraryScreen(controller, scope)
                    else -> AskScreen(controller, scope)
                }
            }
        }
    }

    if (showSettings) {
        SettingsDialog(controller, onDismiss = { showSettings = false })
    }

    val error = controller.errorMessage
    if (error != null) {
        AlertDialog(
            onDismissRequest = { controller.clearError() },
            confirmButton = { TextButton(onClick = { controller.clearError() }) { Text("知道了") } },
            title = { Text("提示") },
            text = { Text(error) },
        )
    }
}
