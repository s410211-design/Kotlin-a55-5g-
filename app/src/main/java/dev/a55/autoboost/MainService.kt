package dev.a55.autoboost

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder

class MainService : Service() {
    @Volatile private var active = false
    private var worker: Thread? = null
    private val controller = Controller()

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "A55 AutoBoost", NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(ID, notification("啟動中"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            active = false
            worker?.interrupt()
            if (worker == null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (!active) {
            active = true
            worker = Thread({ runController() }, "A55-AutoBoost").also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun runController() {
        var rootAcquired = false
        try {
            val rootStatus = CpuGpu.rootStatus()
            if (!rootStatus.startsWith("Root 已取得")) {
                update("$rootStatus；未修改設定")
                return
            }
            rootAcquired = true
            update(rootStatus)
            val cpuNodes = CpuGpu.cpuMinNodes()
            val gpuNode = CpuGpu.gpuMinNode()
            if (cpuNodes.isEmpty()) {
                update("找不到可讀取的 CPU 控制節點")
                return
            }

            while (active && !Thread.currentThread().isInterrupted) {
                val sample = Sensor.sample()
                val thermal = Thermal.state(sample)
                val plan = controller.decide(sample, thermal)

                if (plan.state == "SAFE" || plan.state == "THERMAL") {
                    CpuGpu.restore(this)
                    update("保護模式 · CPU ${sample.cpuLoad?.toInt() ?: "--"}% · ${thermal.name}")
                    Thread.sleep(3_000)
                    continue
                }

                val results = cpuNodes.map { CpuGpu.apply(this, it, plan.cpuMinKhz) }.toMutableList()
                // Do not write GPU controls until this retail firmware's utilization unit is validated.
                if (sample.gpuLoad != null && gpuNode != null) {
                    results += CpuGpu.apply(this, gpuNode, plan.gpuMinKhz)
                }
                if (results.any { !it.ok }) {
                    CpuGpu.restore(this)
                    update("寫入或讀回驗證失敗；已嘗試安全恢復")
                    Thread.sleep(3_000)
                    continue
                }

                val gpuStatus = when {
                    gpuNode == null -> "GPU控制節點不可用"
                    sample.gpuLoad == null -> "GPU負載來源待驗證，未調頻"
                    else -> "GPU已依負載調節"
                }
                update("CPU ${sample.cpuLoad?.toInt() ?: "--"}% · GPU負載 ${sample.gpuLoad?.toInt() ?: "--"}% · ${thermal.name} · $gpuStatus")
                Thread.sleep(1_500)
            }
        } catch (_: InterruptedException) {
            // Stop request; the finally block performs conditional restore.
        } catch (e: Exception) {
            update("控制錯誤：${e.javaClass.simpleName}")
        } finally {
            if (rootAcquired) {
                val restored = runCatching { CpuGpu.restore(this) }.getOrDefault(emptyList())
                update(if (restored.isNotEmpty()) "已停止 · 已恢復 ${restored.size} 個控制點" else "已停止 · 已檢查還原狀態")
            }
            active = false
            worker = null
            stopSelf()
        }
    }

    override fun onDestroy() {
        active = false
        worker?.interrupt()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(text: String): Notification {
        val stopIntent = Intent(this, MainService::class.java).setAction(ACTION_STOP)
        val pending = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder.setContentTitle("A55 AutoBoost").setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止並恢復", pending).build())
            .build()
    }

    private fun update(text: String) {
        getSystemService(NotificationManager::class.java).notify(ID, notification(text))
    }

    companion object {
        private const val CHANNEL = "a55_autoboost"
        private const val ID = 5501
        const val ACTION_STOP = "dev.a55.autoboost.STOP"
    }
}
