package dev.a55.autoboost

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 28, 28, 28)
        }
        val heading = TextView(this).apply {
            text = "A55 全域智慧 Boost\\n依照整機負載與溫度動態調節"
            textSize = 20f
            gravity = Gravity.CENTER
        }
        val info = TextView(this).apply {
            text = "不綁定遊戲或前景 App\\n啟動後請留意常駐通知"
            textSize = 15f
            gravity = Gravity.CENTER
        }
        val start = Button(this).apply {
            text = "啟動自動 Boost"
            setOnClickListener {
                val service = Intent(this@MainActivity, MainService::class.java)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
                info.text = "已送出啟動請求；請查看通知欄的實際狀態"
            }
        }
        val stop = Button(this).apply {
            text = "停止並恢復原值"
            setOnClickListener {
                val service = Intent(this@MainActivity, MainService::class.java).setAction(MainService.ACTION_STOP)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
                info.text = "已要求停止；服務會先執行條件式恢復，再結束"
            }
        }
        layout.addView(heading)
        layout.addView(info)
        layout.addView(start)
        layout.addView(stop)
        setContentView(layout)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
    }
}
