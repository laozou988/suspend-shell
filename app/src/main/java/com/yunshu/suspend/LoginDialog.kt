package com.yunshu.suspend

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.yunshu.suspend.api.ContentApi
import java.util.concurrent.Executors

/**
 * 登录弹窗：输入「会员号 + 注册手机号」，后端主档（ffyh_account）双字段同时匹配才放行。
 * 放行后把 tenant_id / main_card_no 存本地，悬浮屏凭此双标识取数。
 */
object LoginDialog {
    private val io = Executors.newSingleThreadExecutor()

    fun show(ctx: Context, onSuccess: () -> Unit, onCancel: (() -> Unit)? = null) {
        val activity = ctx as? Activity
        if (activity == null || activity.isFinishing) return

        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_login, null)
        val etCard = view.findViewById<EditText>(R.id.etCardNo)
        val etPhone = view.findViewById<EditText>(R.id.etPhone)
        val tvError = view.findViewById<TextView>(R.id.tvLoginError)
        val btnLogin = view.findViewById<Button>(R.id.btnLogin)
        val btnCancel = view.findViewById<TextView>(R.id.btnCancel)

        val dialog = AlertDialog.Builder(ctx).setView(view).setCancelable(false).create()

        btnLogin.setOnClickListener {
            val card = etCard.text.toString().trim()
            val phone = etPhone.text.toString().trim().replace(" ", "").replace("-", "")
            if (card.isEmpty()) {
                tvError.text = "请输入会员号"
                tvError.visibility = android.view.View.VISIBLE
                etCard.requestFocus()
                return@setOnClickListener
            }
            if (phone.isEmpty()) {
                tvError.text = "请输入注册手机号"
                tvError.visibility = android.view.View.VISIBLE
                etPhone.requestFocus()
                return@setOnClickListener
            }
            btnLogin.isEnabled = false
            btnLogin.text = "校验中…"
            tvError.visibility = android.view.View.GONE
            io.execute {
                val result = ContentApi.login(card, phone)
                activity.runOnUiThread {
                    if (activity.isFinishing || dialog.isShowing.not()) return@runOnUiThread
                    if (result.ok) {
                        IdentityStore.save(ctx, result.tenantId, result.mainCardNo.ifEmpty { card }, phone, result.storeName)
                        dialog.dismiss()
                        onSuccess()
                    } else {
                        btnLogin.isEnabled = true
                        btnLogin.text = "登录"
                        tvError.text = result.message.ifEmpty { "会员号或手机号不正确" }
                        tvError.visibility = android.view.View.VISIBLE
                    }
                }
            }
        }

        btnCancel.setOnClickListener {
            dialog.dismiss()
            onCancel?.invoke()
        }

        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = ctx.resources.displayMetrics
            setLayout((dm.widthPixels * 0.86).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }
}
