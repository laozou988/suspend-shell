package com.yunshu.suspend

import android.content.Context

/**
 * 登录态持久化：店铺编码 tenant_id + 会员号 main_card_no + 注册手机号 phone。
 * 登录校验通过后才写入；悬浮屏取数只使用这里的身份，不信任外部传入。
 */
object IdentityStore {
    private const val PREF = "suspend_identity"
    private const val K_TENANT = "tenant_id"
    private const val K_CARD = "main_card_no"
    private const val K_PHONE = "phone"
    private const val K_NAME = "name"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun save(ctx: Context, tenantId: String, mainCardNo: String, phone: String, name: String) {
        sp(ctx).edit()
            .putString(K_TENANT, tenantId)
            .putString(K_CARD, mainCardNo)
            .putString(K_PHONE, phone)
            .putString(K_NAME, name)
            .apply()
    }

    fun clear(ctx: Context) {
        sp(ctx).edit().clear().apply()
    }

    fun tenantId(ctx: Context): String = sp(ctx).getString(K_TENANT, "") ?: ""
    fun mainCardNo(ctx: Context): String = sp(ctx).getString(K_CARD, "") ?: ""
    fun phone(ctx: Context): String = sp(ctx).getString(K_PHONE, "") ?: ""
    fun storeName(ctx: Context): String = sp(ctx).getString(K_NAME, "") ?: ""

    fun isLoggedIn(ctx: Context): Boolean =
        tenantId(ctx).isNotEmpty() && mainCardNo(ctx).isNotEmpty()
}
