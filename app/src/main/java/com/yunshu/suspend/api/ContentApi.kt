package com.yunshu.suspend.api

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 一个内容模块：模块标题 + 若干可独立复制的条目 */
data class ContentModule(val moduleTitle: String, val items: List<String>)

/**
 * 悬浮屏取数结果：店铺编码 + 会员号 + 标题 + 模块列表
 * 身份随产物下发，端侧须与本地绑定身份比对，不一致禁止渲染。
 */
data class ContentData(
    val tenantId: String,
    val mainCardNo: String,
    val title: String,
    val modules: List<ContentModule>,
    val productType: String = "",
    val channelCode: String = ""
) {
    fun matchIdentity(tenantId: String?, mainCardNo: String?): Boolean =
        !tenantId.isNullOrEmpty() && !mainCardNo.isNullOrEmpty() &&
            this.tenantId == tenantId && this.mainCardNo == mainCardNo
}

/** 登录校验结果：会员号 + 注册手机号匹配后返回店铺编码 */
data class LoginResult(
    val ok: Boolean,
    val message: String,
    val tenantId: String = "",
    val mainCardNo: String = "",
    val storeName: String = ""
)

/**
 * 微莱客公开接口（免 token）：
 *   登录校验：POST /overlay/login              body { main_card_no, phone }
 *   内容拉取：GET  /overlay/latest?tenant_id=&main_card_no=
 */
object ContentApi {

    private const val BASE = "https://yyht.yswyz.plusit.vip/api/admin/public-wlk"

    val loginUrl: String = "$BASE/overlay/login"
    val latestUrl: String = "$BASE/overlay/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    /** 创建可取消的取数请求（悬浮屏收起时 cancel 断开远程取数） */
    fun newCall(url: String): Call =
        client.newCall(Request.Builder().url(url).get().build())

    /** 拼取数地址：店铺编码 + 会员号双标识 */
    fun buildUrl(baseUrl: String, tenantId: String, mainCardNo: String): String {
        val sep = if (baseUrl.contains("?")) "&" else "?"
        return baseUrl.trimEnd('/') + sep +
            "tenant_id=" + java.net.URLEncoder.encode(tenantId, "UTF-8") +
            "&main_card_no=" + java.net.URLEncoder.encode(mainCardNo, "UTF-8")
    }

    /** 登录校验（同步调用，须在子线程执行）：只认主档里「会员号 + 注册手机号」同时匹配的记录 */
    fun login(mainCardNo: String, phone: String): LoginResult {
        return try {
            val payload = JSONObject()
                .put("main_card_no", mainCardNo)
                .put("phone", phone)
                .toString()
            val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder().url(loginUrl).post(body).build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string() ?: ""
                val root = JSONObject(text)
                val code = root.optInt("code", 0)
                if (code == 200) {
                    val d = root.optJSONObject("data") ?: JSONObject()
                    val tid = d.optString("tenant_id", "")
                    if (tid.isEmpty()) return LoginResult(false, "账号未绑定店铺，请联系客服")
                    LoginResult(
                        true,
                        "登录成功",
                        tid,
                        d.optString("main_card_no", mainCardNo),
                        d.optString("name", "")
                    )
                } else {
                    LoginResult(false, root.optString("message", "会员号或手机号不正确"))
                }
            }
        } catch (e: Exception) {
            LoginResult(false, "网络异常，请检查网络后重试")
        }
    }

    fun parse(body: String): ContentData? {
        return try {
            val root = JSONObject(body)
            val json = root.optJSONObject("data") ?: root
            val tenantId = json.optString("tenant_id", "")
            val mainCardNo = json.optString("main_card_no", "")
            if (tenantId.isEmpty() || mainCardNo.isEmpty()) return null
            val title = json.optString("title", "生成结果")
            val modules = ArrayList<ContentModule>()
            val arr = json.optJSONArray("modules")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val mt = m.optString("moduleTitle", "")
                    val items = ArrayList<String>()
                    val it = m.optJSONArray("items")
                    if (it != null) {
                        for (j in 0 until it.length()) {
                            val s = it.optString(j, "")
                            if (s.isNotEmpty()) items.add(s)
                        }
                    }
                    if (mt.isNotEmpty() || items.isNotEmpty()) {
                        modules.add(ContentModule(mt, items))
                    }
                }
            } else {
                val content = json.optString("content", "")
                if (content.isNotEmpty()) modules.add(ContentModule("", content.split("\n")))
            }
            val channelCode = json.optString("channel_code", "")
            val productType = json.optString("product_type", "")
            ContentData(tenantId, mainCardNo, title, modules, productType, channelCode)
        } catch (e: Exception) {
            null
        }
    }
}
