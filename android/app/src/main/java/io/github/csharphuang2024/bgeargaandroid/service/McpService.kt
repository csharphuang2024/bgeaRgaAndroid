package io.github.csharphuang2024.bgeargaandroid.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.csharphuang2024.bgeargaandroid.R
import io.github.csharphuang2024.bgeargaandroid.data.AppGraph
import io.github.csharphuang2024.bgeargaandroid.data.AppSettings
import io.github.csharphuang2024.bgeargaandroid.mcp.McpServerManager
import io.github.csharphuang2024.bgeargaandroid.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 前台服务：保持知识库 MCP 服务在后台可用。
 * 服务启动时会打开知识库（加载 BGE 模型）并启动 HTTP MCP。
 */
class McpService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "知识库 MCP 服务", NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(NOTIFICATION_ID, buildNotification("正在启动…"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        scope.launch {
            runCatching {
                val repository = AppGraph.repository(this@McpService)
                repository.open()
                McpServerManager.start(this@McpService, repository, AppSettings(this@McpService))
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, buildNotification(McpServerManager.status))
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        McpServerManager.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(text: String): Notification {
        val pending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("本地知识库 MCP")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "mcp_knowledge_base"
        private const val NOTIFICATION_ID = 42

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, McpService::class.java))
            }
        }
    }
}
