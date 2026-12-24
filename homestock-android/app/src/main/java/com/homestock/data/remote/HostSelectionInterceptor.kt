package com.homestock.data.remote

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Rewrites every request to point at the NAS host/port currently configured in
 * settings, so we never have to rebuild the Retrofit instance when the user
 * changes the NAS address.
 */
class HostSelectionInterceptor : Interceptor {

    private data class Target(val host: String, val port: Int)

    // Host and port are swapped together so a request never sees the new
    // host with the old port (two separate atomics could be read torn).
    @Volatile
    private var target = Target(NasAddress.DEFAULT_HOST, NasAddress.DEFAULT_PORT)

    fun update(newHost: String, newPort: Int) {
        // Normalise legacy / pasted values ("http://1.2.3.4:8080/") when we
        // can; otherwise keep the raw value and let intercept() report it.
        val parsed = NasAddress.parse(newHost, newPort)
        target = if (parsed != null) {
            Target(parsed.host, parsed.port)
        } else {
            Target(newHost.trim(), newPort)
        }
    }

    fun baseHttpUrl(): String = target.let { "http://${it.host}:${it.port}" }

    fun baseWsUrl(): String = target.let { "ws://${it.host}:${it.port}/ws" }

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val t = target
        // OkHttp crashes the whole app when an interceptor throws anything
        // other than an IOException on a background call, so an invalid
        // host/port must surface as an IOException (= "NAS unreachable").
        val newUrl = try {
            original.url.newBuilder()
                .scheme("http")
                .host(t.host)
                .port(t.port)
                .build()
        } catch (e: IllegalArgumentException) {
            throw IOException(
                "Adresse du NAS invalide (${t.host}:${t.port}). " +
                    "Corrigez-la dans Réglages → Avancé → Serveur NAS.",
                e,
            )
        }
        return chain.proceed(original.newBuilder().url(newUrl).build())
    }
}
