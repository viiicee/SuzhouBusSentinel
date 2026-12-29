package com.suzhou.bussentinel.data.api

import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient

/** A private client. A missing intermediate may be supplied, but the system root and SAN
 * must still validate. No trust decision or cookie is shared with other hosts. */
internal object BusTransport {
    const val HOST = "app.szgjgs.com"
    const val PORT = 58050
    const val BASE = "https://$HOST:$PORT/smartbus/forservice/mobile/BusService/MiniApps/"

    fun build(intermediate: X509Certificate?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(17, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false)
            // Safe for these idempotent GETs if a reused socket was closed by the server.
            .connectionPool(ConnectionPool(3, 25, TimeUnit.SECONDS))
            .retryOnConnectionFailure(true)
        val verifier = builder.build().hostnameVerifier
        if (intermediate != null) {
            val platform = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().single()
            // Both paths below invoke the platform's full chain validation.
            @android.annotation.SuppressLint("CustomX509TrustManager")
            val trust = object : X509TrustManager by platform {
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                    try {
                        platform.checkServerTrusted(chain, authType)
                    } catch (error: CertificateException) {
                        val leaf = chain.firstOrNull() ?: throw error
                        if (leaf.issuerX500Principal != intermediate.subjectX500Principal) throw error
                        platform.checkServerTrusted(arrayOf(leaf, intermediate), authType)
                    }
                }
            }
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
            builder.sslSocketFactory(ssl.socketFactory, trust)
        }
        return builder.hostnameVerifier { host, session ->
            host == HOST && verifier.verify(host, session)
        }.addInterceptor { chain ->
            val url = chain.request().url
            require(url.isHttps && url.host == HOST && url.port == PORT)
            chain.proceed(chain.request())
        }.build()
    }
}
