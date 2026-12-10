package com.ai.assistance.operit.api.chat.llmprovider

import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/**
 * 模型请求的 HTTPS 校验策略。
 *
 * 原始实现无条件关闭证书链与主机名校验，所有模型请求（含 API Key 与对话内容）都可被中间人
 * 截获和篡改。本地二改版本改为默认校验。
 *
 * 需要连接自签证书中转站时，把 [allowInsecure] 置为 true 才会放行；该开关默认关闭，
 * 且只应由使用者在明确知晓风险的情况下自行开启。
 */
internal object UnsafeModelSsl {
    /**
     * 是否允许跳过证书校验。
     *
     * 默认 false：走系统信任链，证书不匹配即连接失败。
     * 置为 true 后所有模型请求都不再校验证书与主机名。
     */
    @Volatile
    var allowInsecure: Boolean = false

    fun apply(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        if (!allowInsecure) {
            // 保持 OkHttp 默认行为：系统 CA 校验 + 主机名校验。
            return builder
        }

        val trustManager =
            object : X509TrustManager {
                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?
                ) {}

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?
                ) {}

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())

        return builder
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
    }
}