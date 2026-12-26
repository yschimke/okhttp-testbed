/*
 * Copyright (c) 2026 OkHttp Authors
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
package okhttp.testbed.network

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isNotNull
import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testSuite
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps

/**
 * The same servers [EchTest] calls, reached through Conscrypt 2.7.0 instead of through the JDK's
 * TLS stack.
 *
 * [EchTest] fails its `sni=encrypted` assertions on the JVM, and that is a true result: OkHttp's
 * JVM platforms do not enable ECH. Conscrypt is now a published TLS stack the JVM can load to
 * encrypt a client hello. This suite supplies Conscrypt and a network security policy that says
 * ECH is allowed, and leaves everything else to OkHttp. When these pass and [EchTest] doesn't,
 * the difference is the work still to be done, and it is a small and specific piece of work:
 *
 *  * `ConscryptPlatform.configureTlsExtensions` accepts an `echConfigList` and ignores it. It
 *    needs to call `Conscrypt.setEchConfigList`, the way `Android10Platform` does.
 *  * `ConscryptPlatform.getEchRetryConfig` doesn't exist. Android's reads the retry config out
 *    of an `EchConfigMismatchException`; Conscrypt's OpenJDK `Platform` throws away both the
 *    retry configs and the public name, so on the JVM there is nothing to read. That one is a
 *    Conscrypt change, not an OkHttp change, which is why the stale-config case from [EchTest]
 *    has no counterpart here.
 *
 * Conscrypt 2.7.0 is consumed from Maven Central like the other test dependencies.
 */
val EchConscryptTest by testSuite(testConfig = TestConfig.requires(Endpoint.CLOUDFLARE_DOH)) {
  testFixture { ConscryptEchClient() } asContextForEach {
    test("cloudflareAcceptsAnEncryptedClientHello", testConfig = TestConfig.requires(Endpoint.CLOUDFLARE_ECH)) {
      // Also exercises that the configured ECH policy reaches Conscrypt's engine socket; see
      // https://github.com/google/conscrypt/issues/1562.
      val body = get("https://cloudflare-ech.com/cdn-cgi/trace")
      record("cloudflareAcceptsAnEncryptedClientHello", "cloudflare-ech.com")

      assertThat(socketFactory.encryptedHostnames).contains("cloudflare-ech.com")
      assertThat(body).contains("sni=encrypted")
    }

    test("tlsEchDevAcceptsAnEncryptedClientHello", testConfig = TestConfig.requires(Endpoint.TLS_ECH_DEV)) {
      val body = get("https://tls-ech.dev/")
      record("tlsEchDevAcceptsAnEncryptedClientHello", "tls-ech.dev")

      assertThat(socketFactory.encryptedHostnames).contains("tls-ech.dev")

      // Only the heading identifies the server we reached; every page links to all of the others.
      assertThat(body).contains("<h1>tls-ech.dev</h1>")
      assertThat(body).contains("You are using ECH")
      assertThat(body).doesNotContain("not using ECH")
    }

    test("defoIeAcceptsAnEncryptedClientHello", testConfig = TestConfig.requires(Endpoint.DEFO_IE)) {
      val body = get("https://defo.ie/ech-check.php")
      record("defoIeAcceptsAnEncryptedClientHello", "defo.ie")

      assertThat(socketFactory.encryptedHostnames).contains("defo.ie")
      assertThat(body).contains("SSL_ECH_STATUS: SUCCESS")
    }

    /*
     * FotMob doesn't expose a response marker for ECH. These checks are conditional on the
     * hostname publishing an ECHConfigList: if it does, we verify OkHttp discovers that HTTPS
     * record and Conscrypt receives the config before the TLS connection is made. The response
     * itself is only a reachability check and does not claim that the server accepted ECH.
     */
    test("fotmobWebIsReachableWhenItAdvertisesEch", testConfig = TestConfig.requires(Endpoint.FOTMOB_WEB)) {
      checkFotmobEch("www.fotmob.com", "https://www.fotmob.com/")
    }

    test("fotmobApiIsReachableWhenItAdvertisesEch", testConfig = TestConfig.requires(Endpoint.FOTMOB_API)) {
      checkFotmobEch("api.fotmob.com", "https://api.fotmob.com/")
    }

    /*
     * TLS 1.2 cannot carry ECH, and this name publishes no config list. A complete client retries
     * after its GREASE ECH is rejected and still connects; OpenJDK Conscrypt currently discards
     * the retry data, so the reporting layer records that failure as an expected limitation.
     */
    test("tls12IsReachedWithoutEch", testConfig = TestConfig.requires(Endpoint.TLS_ECH_DEV)) {
      val body = get("https://tls12.tls-ech.dev/")
      record("tls12IsReachedWithoutEch", "tls12.tls-ech.dev")

      assertThat(body).contains("<h1>tls12.tls-ech.dev</h1>")
      assertThat(body).contains("You are not using ECH")
      assertThat(body).doesNotContain("You are using ECH")
    }

    /*
     * The config list still has to reach OkHttp for any of this to be OkHttp's ECH rather than the
     * suite's. This asserts the half that already works, on the same connection as the rest.
     */
    test("okHttpResolvesTheConfigListFromDns", testConfig = TestConfig.requires(Endpoint.CLOUDFLARE_ECH)) {
      get("https://cloudflare-ech.com/cdn-cgi/trace")
      record("okHttpResolvesTheConfigListFromDns", "cloudflare-ech.com")

      assertThat(dns["cloudflare-ech.com"]).isNotNull()
    }
  }
}

/** OkHttp on Conscrypt, with the config lists it resolved and the hostnames they were used for. */
private class ConscryptEchClient {
  val dns: EchRecordingDns
  val socketFactory: EchSocketFactory

  private val client: OkHttpClient

  init {
    assumeTrue(ConscryptEch.isSupported) {
      "requires Conscrypt 2.7.0 with ECH support on this platform."
    }

    val trustManager = EchEnablingTrustManager(ConscryptEch.platformTrustManager())
    val sslContext = ConscryptEch.sslContext(trustManager)

    // Conscrypt for the bootstrap client too, so one TLS stack is under test rather than two.
    // The resolver is addressed by IP, so resolving it doesn't need a resolver.
    val bootstrapClient =
      OkHttpClient
        .Builder()
        .sslSocketFactory(sslContext.socketFactory, trustManager)
        .build()

    dns =
      EchRecordingDns(
        DnsOverHttps
          .Builder()
          .client(bootstrapClient)
          .url("https://1.1.1.1/dns-query".toHttpUrl())
          .includeServiceMetadata(true)
          .build(),
      )

    socketFactory = EchSocketFactory(sslContext.socketFactory, dns)

    client =
      bootstrapClient
        .newBuilder()
        .sslSocketFactory(socketFactory, trustManager)
        .dns(dns)
        .build()
  }

  fun get(url: String): String =
    client.newCall(Request(url.toHttpUrl())).execute().use { it.body.string() }

  fun checkFotmobEch(
    hostname: String,
    url: String,
  ) {
    get(url)
    record("${hostname}IsReachableWhenItAdvertisesEch", hostname)

    // FotMob can change DNS independently of this testbed. Skip the ECH assertion if it no
    // longer publishes a config; the endpoint probe and request above still establish reachability.
    assumeTrue(dns[hostname] != null) { "$hostname does not publish an ECHConfigList" }
    assertThat(socketFactory.encryptedHostnames).contains(hostname)
  }

  fun record(
    case: String,
    server: String,
  ) {
    EchResultReport.record(
      suite = "EchConscryptTest",
      case = case,
      server = server,
      platform = "CONSCRYPT_DIRECT",
      attempts = listOf(EchResultReport.Attempt("dns", dns[server])),
    )
  }
}
