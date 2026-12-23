package org.olliefms.cab

import android.util.Log
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import org.conscrypt.Conscrypt

/**
 * Agrees on keys the post-quantum way (X25519MLKEM768) with a server that can, so that a recording of what the
 * tablet sends can't be opened later. Android's own TLS does not do it up to Android 17, so the app brings
 * Conscrypt. Which certificates are trusted stays Android's to say; [authorities] is for tests.
 */
fun OkHttpClient.Builder.postQuantum(authorities: KeyStore? = null): OkHttpClient.Builder = try {
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(authorities) }.trustManagers.filterIsInstance<X509TrustManager>().first()
    val tls = SSLContext.getInstance("TLS", Conscrypt.newProvider()).apply { init(null, arrayOf(trust), null) }
    sslSocketFactory(tls.socketFactory, trust)
} catch (e: GeneralSecurityException) {
    withAndroidsOwn(e)
} catch (e: LinkageError) {
    // No native library for this processor.
    withAndroidsOwn(e)
}

/** Android's TLS is safe today, and a tablet that can't reach the office is worse. */
private fun OkHttpClient.Builder.withAndroidsOwn(e: Throwable) = also { Log.w("Cab", "No post-quantum TLS", e) }
