package com.yunshu.suspend

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvAccount: TextView
    private var loginShowing = false
    private var pendingAfterLogin: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Android 13+ 通知权限（前台服务常驻通知）
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                100
            )
        }

        tvStatus = findViewById(R.id.tvStatus)
        tvAccount = findViewById(R.id.tvAccount)
        val btn = findViewById<Button>(R.id.btnOverlay)

        refreshStatus()
        refreshAccount()

        // 点击账号行可切换账号（重新弹登录）
        tvAccount.setOnClickListener {
            pendingAfterLogin = null
            showLogin()
        }

        btn.setOnClickListener {
            // 未登录先弹登录，校验通过后再继续开悬浮屏
            ensureLogin { openOverlayFlow() }
        }

        // 首次进入：未登录直接弹登录弹窗
        if (!IdentityStore.isLoggedIn(this)) showLogin()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshAccount()
        if (!IdentityStore.isLoggedIn(this)) {
            showLogin()
            return
        }
        // 从授权页返回后自动启动悬浮屏（须已登录）
        if (Settings.canDrawOverlays(this) && !OverlayService.isRunning) {
            startOverlay()
        }
    }

    private fun refreshStatus() {
        tvStatus.text = if (Settings.canDrawOverlays(this)) "悬浮窗权限：已开启" else "悬浮窗权限：未开启"
    }

    private fun refreshAccount() {
        if (IdentityStore.isLoggedIn(this)) {
            val name = IdentityStore.storeName(this)
            tvAccount.text = if (name.isNotEmpty()) {
                "已登录：${IdentityStore.mainCardNo(this)} · $name"
            } else {
                "已登录：${IdentityStore.mainCardNo(this)}"
            }
        } else {
            tvAccount.text = "未登录，点击登录"
        }
    }

    private fun ensureLogin(action: () -> Unit) {
        if (IdentityStore.isLoggedIn(this)) {
            action()
            return
        }
        pendingAfterLogin = action
        showLogin()
    }

    private fun showLogin() {
        if (loginShowing || isFinishing) return
        loginShowing = true
        LoginDialog.show(
            this,
            onSuccess = {
                loginShowing = false
                refreshAccount()
                val action = pendingAfterLogin
                pendingAfterLogin = null
                action?.invoke()
            },
            onCancel = {
                loginShowing = false
                pendingAfterLogin = null
            }
        )
    }

    private fun openOverlayFlow() {
        if (Settings.canDrawOverlays(this)) {
            startOverlay()
        } else {
            // 跳转系统授权页开启「显示在其他应用上层」
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }
    }

    private fun startOverlay() {
        if (!IdentityStore.isLoggedIn(this)) {
            showLogin()
            return
        }
        val intent = Intent(this, OverlayService::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}
