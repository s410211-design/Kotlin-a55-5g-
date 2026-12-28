package dev.a55.autoboost

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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
        if (!active) {
            active = true
            worker = Thread({ runController() }, "A55-AutoBoost").also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun runController() {
        if (!CpuGpu.rootAvailable()) {
            update("Root 不可用；未修改設定")
            stopSelf()
            return
        }
        val cpuNodes = CpuGpu.cpuMinNodes()
        val gpuNode = CpuGpu.gpuMinNode()
        if (cpuNodes.isEmpty()) {
            update("找不到 CPU 控制節點")
            stopSelf()
            return
        }
        while (active && !Thread.currentThread().isInterrupted) {
            try {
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
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                update("控制錯誤：${e.javaClass.simpleName}")
                CpuGpu.restore(this)
                try { Thread.sleep(3_000) } catch (_: InterruptedException) { break }
            }
        }
    }

    override fun onDestroy() {
        active = false
        worker?.interrupt()
        worker?.join(1_000)
        CpuGpu.restore(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder.setContentTitle("A55 AutoBoost").setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage).setOngoing(true).build()
    }

    private fun update(text: String) {
        getSystemService(NotificationManager::class.java).notify(ID, notification(text))
    }

    companion object {
        private const val CHANNEL = "a55_autoboost"
        private const val ID = 5501
    }
}
