/*
 * Copyright (C) 2026 Square, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package okhttp.testbed.containers

import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.decodeCertificatePem
import org.conscrypt.Conscrypt
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.testcontainers.containers.GenericContainer

/**
 * What [NamedGroupsTest] and [NamedGroupsReportTest] share: OkHttp clients restricted to a list of
 * named groups, one per provider, and the parts of `test-server`'s `/tls` they read.
 */
class NamedGroupsFixture(
  private val server: GenericContainer<*>,
) {
  private val certificates: HandshakeCertificates by lazy {
    val caPem =
      OkHttpClient()
        .newCall(Request(url(TestServer.PLAIN_PORT, "/ca.pem", scheme = "http")))
        .execute()
        .use { response ->
          check(response.code == 200) { "the fixture CA is not being served: HTTP ${response.code}" }
          response.body.string()
        }

    HandshakeCertificates
      .Builder()
      .addTrustedCertificate(caPem.decodeCertificatePem())
      .build()
  }

  private val conscrypt by lazy { Conscrypt.newProvider() }

  /**
   * Conscrypt's own trust manager for the fixture CA. The JDK's can't be paired with a Conscrypt
   * socket: in TLS 1.3 Conscrypt reports the server's auth type as `GENERIC`, which the JDK's
   * end-entity checker rejects ("Unknown authType: GENERIC") for a certificate with key usage.
   */
  private val conscryptTrustManager: X509TrustManager by lazy {
    val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())
    keyStore.load(null, null)
    certificates.trustManager.acceptedIssuers.forEachIndexed { i, ca -> keyStore.setCertificateEntry("ca$i", ca) }
    val factory = TrustManagerFactory.getInstance("PKIX", conscrypt)
    factory.init(keyStore)
    factory.trustManagers.single() as X509TrustManager
  }

  /** A client on Conscrypt, which sets named groups on every JDK and offers X25519MLKEM768. */
  fun conscryptClient(vararg namedGroups: String): OkHttpClient {
    assumeTrue(Conscrypt.isAvailable(), "Conscrypt's native library is unavailable here")
    return client(Provider.CONSCRYPT, namedGroups.toList())
  }

  /** A client on the JDK's own JSSE, which can only set named groups from Java 20. */
  fun jsseClient(vararg namedGroups: String): OkHttpClient {
    assumeTrue(NamedGroupsSocketFactory.jdkSupported, "SSLParameters.setNamedGroups needs Java 20")
    return client(Provider.JSSE, namedGroups.toList())
  }

  /**
   * A client on [provider], offering [namedGroups] or, if null, whatever the provider offers by
   * default. Call [unsupportedReason] first: this doesn't skip the test on a platform that can't.
   */
  fun client(
    provider: Provider,
    namedGroups: List<String>?,
  ): OkHttpClient {
    val sslSocketFactory =
      when (provider) {
        Provider.JSSE -> {
          certificates.sslSocketFactory()
        }

        Provider.CONSCRYPT -> {
          val sslContext = SSLContext.getInstance("TLS", conscrypt)
          sslContext.init(null, arrayOf(conscryptTrustManager), null)
          sslContext.socketFactory
        }
      }
    val trustManager =
      when (provider) {
        Provider.JSSE -> certificates.trustManager
        Provider.CONSCRYPT -> conscryptTrustManager
      }

    return OkHttpClient
      .Builder()
      .sslSocketFactory(
        if (namedGroups != null) NamedGroupsSocketFactory(sslSocketFactory, namedGroups) else sslSocketFactory,
        trustManager,
      ).build()
  }

  /** The TLS providers compared here, by the name the report and the site use for them. */
  enum class Provider(
    val label: String,
  ) {
    JSSE("JSSE"),
    CONSCRYPT("Conscrypt"),
    ;

    /** Why this provider can't run a probe here, or null if it can. */
    fun unsupportedReason(configuresGroups: Boolean): String? =
      when {
        this == CONSCRYPT && !Conscrypt.isAvailable() -> "Conscrypt's native library is unavailable here"
        this == JSSE && configuresGroups && !NamedGroupsSocketFactory.jdkSupported -> "SSLParameters.setNamedGroups needs Java 20"
        else -> null
      }
  }

  /** The `/tls` body, raw. A few fields do not justify a JSON dependency — as in `ClientHelloTest`. */
  fun report(
    client: OkHttpClient,
    port: Int,
  ): String =
    client.newCall(Request(url(port, "/tls"))).execute().use { response ->
      check(response.code == 200) { "/tls answered HTTP ${response.code}" }
      response.body.string()
    }

  private fun url(
    port: Int,
    path: String,
    scheme: String = "https",
  ): HttpUrl = "$scheme://${server.host}:${server.getMappedPort(port)}$path".toHttpUrl()

  companion object {
    /** The Conscrypt on the classpath, for the report; Conscrypt rows don't vary by JDK, but do by this. */
    val conscryptVersion: String
      get() =
        if (Conscrypt.isAvailable()) {
          Conscrypt.version().let { "${it.major()}.${it.minor()}.${it.patch()}" }
        } else {
          ""
        }

    // The JDK's standard names, which Conscrypt accepts as well. test-server reports Go's names
    // for the same groups, which differ for the NIST curves: secp256r1 comes back as CurveP256.
    const val X25519MLKEM768 = "X25519MLKEM768"
    const val X25519 = "x25519"
    const val SECP256R1 = "secp256r1"
    const val SECP384R1 = "secp384r1"

    /** Chrome's `supported_groups`, less GREASE: the list a pinned `ConnectionSpec` would copy. */
    val CHROME_GROUPS = arrayOf(X25519MLKEM768, X25519, SECP256R1, SECP384R1)

    /** The group the handshake settled on, in Go's naming. */
    fun String.negotiatedGroup(): String? = Regex("\"group\"\\s*:\\s*\"([^\"]*)\"").find(this)?.groupValues?.get(1)

    /** The ClientHello's `supported_groups`, in the order sent, in Go's naming. */
    fun String.offeredGroups(): List<String> {
      val array = Regex("\"supportedCurves\"\\s*:\\s*\\[([^\\]]*)]").find(this)?.groupValues?.get(1).orEmpty()
      return Regex("\"([^\"]*)\"").findAll(array).map { it.groupValues[1] }.toList()
    }

    /** Whether the server had to ask again because no key share matched a group it takes. */
    fun String.helloRetryRequest(): Boolean? =
      Regex("\"helloRetryRequest\"\\s*:\\s*(true|false)").find(this)?.groupValues?.get(1)?.toBoolean()
  }
}
