/*
 * Copyright (C) 2026 Block, Inc.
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
package okhttp.testbed.android.ech

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.testSuite
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import okhttp3.dnsoverhttps.DnsOverHttps

/**
 * [okhttp.testbed.network.EchTest]'s cases, on the one platform where they can all pass.
 *
 * The JVM suite reaches the same servers through the JDK's TLS stack, which cannot encrypt a
 * client hello: its route assertions pass and its assertions about what the server saw do not.
 * That is a finding about the platform rather than about OkHttp, and it is only legible against
 * a platform where the whole thing works. This is that platform — Android 16 QPR2, API 37, where
 * `android.net.ssl.EchConfigList` is what OkHttp's Android platform hands the config list to.
 *
 * [EncryptedClientHelloTest] covers the same feature against containers on the host, which is a
 * different job: it can arrange a stale config and a server that refuses to offer a new one, and
 * it doesn't depend on anyone else's uptime. This one covers the servers real clients meet, and
 * makes the public-server results comparable across the JVM and Android rows of the status page.
 *
 * Two cases from the JVM suite don't cross over in the other direction, and remain in
 * OkHttp's own `android-test`: the `AndroidDns` variant, and the one covering a host excluded by
 * `network_security_config.xml`. Both are Android platform behaviour, not OkHttp's.
 */
val PublicEncryptedClientHelloTest by testSuite(
  testConfig =
    TestConfig
      // ECH requires Android API 37.
      .onlyIf(Build.VERSION.SDK_INT >= 37)
      // `run-ech-test.sh` says when the emulator has no outbound route to the public DoH resolver.
      .onlyIf(InstrumentationRegistry.getArguments().getString("publicNetworkAvailable") != "false"),
) {
  testFixture { echClient() } asParameterForEach {
    test("cloudflareUsesEch") { client ->
      val call = client.newCall(Request("https://cloudflare-ech.com/cdn-cgi/trace".toHttpUrl()))
      call.execute().use { response ->
        record(call, "cloudflareUsesEch", "cloudflare-ech.com")
        assertThat(call.routeList.routes.single().echConfigList).isNotNull()

        val body = response.body.string()
        assertThat(body).contains("sni=encrypted")
      }
    }

    test("echIsAcceptedOnTlsEchDev") { client ->
      val call = client.newCall(Request("https://tls-ech.dev/".toHttpUrl()))
      call.execute().use { response ->
        record(call, "echIsAcceptedOnTlsEchDev", "tls-ech.dev")
        assertThat(call.routeList.routes.single().echConfigList).isNotNull()

        val body = response.body.string()

        // Only the heading identifies the server we reached; every page links to all of the others.
        assertThat(body).contains("<h1>tls-ech.dev</h1>")
        assertThat(body).contains("You are using ECH")
        assertThat(body).doesNotContain("not using ECH")
      }
    }

    test("echIsRetriedOnStaleTlsEchDev") { client ->
      val call = client.newCall(Request("https://stale.tls-ech.dev/".toHttpUrl()))
      call.execute().use { response ->
        record(call, "echIsRetriedOnStaleTlsEchDev", "stale.tls-ech.dev")
        val routes = call.routeList.routes
        assertThat(routes).hasSize(2)
        assertThat(routes[0].echConfigList).isNotNull()
        assertThat(routes[1].echConfigList).isNotNull()

        val body = response.body.string()
        assertThat(body).contains("<h1>stale.tls-ech.dev</h1>")
        assertThat(body).contains("You are using ECH")
        assertThat(body).doesNotContain("not using ECH")
      }
    }

    /*
     * This page redirects to 'https://wrong.tls-ech.dev:445/', but nothing is listening on that port
     * on that server.
     */
    test("echIsAcceptedOnWrongTlsEchDev") { client ->
      val verifiedHostnames = mutableListOf<String>()
      val hostnameVerifier = client.hostnameVerifier
      val recordingClient =
        client
          .newBuilder()
          .hostnameVerifier { hostname, session ->
            verifiedHostnames += hostname
            hostnameVerifier.verify(hostname, session)
          }.followRedirects(false)
          .build()

      val call = recordingClient.newCall(Request("https://wrong.tls-ech.dev/".toHttpUrl()))
      call.execute().use { response ->
        record(call, "echIsAcceptedOnWrongTlsEchDev", "wrong.tls-ech.dev")
        assertThat(call.routeList.routes.single().echConfigList).isNotNull()

        assertThat(response.code).isEqualTo(302)
        assertThat(response.headers["Location"])
          .isEqualTo("https://wrong.tls-ech.dev:445/")
        assertThat(verifiedHostnames).contains("wrong.tls-ech.dev")
      }
    }

    /* TLS 1.2 cannot carry ECH. */
    test("tlsIsNotUsedOnTls12TlsEchDev") { client ->
      val call = client.newCall(Request("https://tls12.tls-ech.dev/".toHttpUrl()))
      call.execute().use { response ->
        record(call, "tlsIsNotUsedOnTls12TlsEchDev", "tls12.tls-ech.dev")
        val routes = call.routeList.routes
        assertThat(routes).hasSize(2)
        assertThat(routes[0].echConfigList).isNotNull()
        assertThat(routes[1].echConfigList).isNull()

        val body = response.body.string()
        assertThat(body).contains("<h1>tls12.tls-ech.dev</h1>")
        assertThat(body).contains("You are not using ECH")
        assertThat(body).doesNotContain("You are using ECH")
      }
    }

    test("echIsAcceptedOnDefoIe") { client ->
      val call = client.newCall(Request("https://defo.ie/ech-check.php".toHttpUrl()))
      call.execute().use { response ->
        record(call, "echIsAcceptedOnDefoIe", "defo.ie")
        assertThat(call.routeList.routes.single().echConfigList).isNotNull()

        val body = response.body.string()
        assertThat(body).contains("SSL_ECH_STATUS: SUCCESS")
      }
    }
  }
}

private fun echClient(): OkHttpClient {
  val bootstrapClient = OkHttpClient()

  // DNS server is addressed by IP, so resolving the resolver doesn't need a resolver.
  val dns =
    DnsOverHttps
      .Builder()
      .client(bootstrapClient)
      .url("https://1.1.1.1/dns-query".toHttpUrl())
      // HTTPS records, which is where the ECH config list arrives.
      .includeServiceMetadata(true)
      .build()

  return bootstrapClient
    .newBuilder()
    .addNetworkInterceptor(RouteTagger)
    .dns(dns)
    .build()
}

private fun record(
  call: Call,
  case: String,
  server: String,
) {
  EchResultReport.record(
    suite = "PublicEncryptedClientHelloTest",
    case = case,
    server = server,
    attempts =
      call.routeList.routes.mapIndexed { index, route ->
        val source =
          when {
            index == 0 -> "dns"
            route.echConfigList != null -> "retry"
            else -> "fallback"
          }
        EchResultReport.Attempt(source, route.echConfigList?.toByteArray())
      },
  )
}

/**
 * Collect Route information to confirm we sent an ECH config list to our TLS stack. Unlike the
 * JVM suite, here the assertions about what the *server* saw are expected to hold too.
 */
private object RouteTagger : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val routeList = chain.call().routeList
    routeList.routes += chain.connection()!!.route()
    return chain.proceed(chain.request())
  }
}

private val Call.routeList: RouteList
  get() = tag(RouteList::class) { RouteList() }

/** All of the routes used to retrieve an HTTP response. */
private class RouteList {
  val routes = mutableListOf<Route>()
}
