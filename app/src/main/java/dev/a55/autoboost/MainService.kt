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
            stopSelf()
            return START_NOT_STICKY
        }
        if (!active) {
            active = true
            worker = Thread({ runController() }, "A55-AutoBoost").also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun runController() {
        try {
            if (!CpuGpu.rootAvailable()) {
                update("Root 不可用；未修改設定")
                return
            }
            val cpuNodes = CpuGpu.cpuMinNodes()
            val gpuNode = CpuGpu.gpuMinNode()
            if (cpuNodes.isEmpty()) {
                update("找不到 CPU 控制節點")
                return
            }
            while (active && !Thread.currentThread().isInterrupted) {
                val sample = Sensor.sample()
                val thermal = Thermal.state(sample)
                val plan = controller.decide(sample, thermal)
                cpuNodes.forEach { CpuGpu.apply(this, it, plan.cpuMinKhz) }
                if (gpuNode != null && plan.gpuMinKhz != null) CpuGpu.apply(this, gpuNode, plan.gpuMinKhz)
                update("CPU ${sample.cpuLoad?.toInt() ?: "--"}% · GPU ${sample.gpuLoad?.toInt() ?: "--"}% · ${thermal.name}")
                if (thermal == ThermalState.CRITICAL || thermal == ThermalState.UNKNOWN) {
                    CpuGpu.restore(this)
                    Thread.sleep(5_000)
                } else Thread.sleep(1_500)
            }
        } catch (_: InterruptedException) {
            // Normal stop path.
        } catch (e: Exception) {
            update("控制錯誤：${e.javaClass.simpleName}")
        } finally {
            CpuGpu.restore(this)
            active = false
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
        private const val ACTION_STOP = "dev.a55.autoboost.STOP"
    }
}
