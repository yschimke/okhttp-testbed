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
package okhttp.testbed.android.minsdk

import androidx.test.platform.app.InstrumentationRegistry
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.net.InetAddress
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Route
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import org.junit.Test

/**
 * An OkHttp set up for Encrypted Client Hello still works where the platform can't do it.
 *
 * API 21 has no ECH to test. What an application that supports it needs to know is that turning ECH
 * on costs it nothing: a name that publishes an ECH config list connects with an ordinary
 * handshake, rather than failing on a list the platform has no use for.
 *
 * Everything runs on the device. The config list is handed to OkHttp as its DNS would hand it over,
 * and the server is MockWebServer, so no resolver, fixture or network is involved.
 */
class EchConfiguredClientTest {
  @Test
  fun anEchConfigListDoesNotStopTheCall() {
    OkHttp.initialize(InstrumentationRegistry.getInstrumentation().targetContext)

    val certificate = HeldCertificate.Builder().addSubjectAlternativeName(HOSTNAME).build()
    val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
    val clientCertificates =
      HandshakeCertificates
        .Builder()
        .addTrustedCertificate(certificate.certificate)
        .build()

    MockWebServer().use { server ->
      server.useHttps(serverCertificates.sslSocketFactory())
      server.enqueue(MockResponse(body = "hello"))
      server.start(LOOPBACK, 0)

      val routes = mutableListOf<Route>()
      val client =
        OkHttpClient
          .Builder()
          .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
          .dns(EchDns(server.port))
          .addNetworkInterceptor { chain ->
            routes += chain.connection()!!.route()
            chain.proceed(chain.request())
          }.build()

      val url = server.url("/").newBuilder().host(HOSTNAME).build()
      client.newCall(Request(url)).execute().use { response ->
        assertThat(response.code).isEqualTo(200)
        assertThat(response.body.string()).isEqualTo("hello")
      }

      // Otherwise this would pass just as well for a client that never saw the list.
      assertThat(routes.single().echConfigList, name = "the ECH config list on the route").isEqualTo(ECH_CONFIG_LIST)
    }
  }

  /** Answers every name with this device's own address, and an ECH config list to go with it. */
  private class EchDns(
    private val port: Int,
  ) : Dns {
    override fun lookup(hostname: String): List<InetAddress> = listOf(LOOPBACK)

    override fun newCall(request: Dns.Request): Dns.Call =
      object : Dns.Call {
        override val request = request

        override fun enqueue(callback: Dns.Callback) {
          val address = Dns.Record.IpAddress(request.hostname, LOOPBACK)
          val metadata = Dns.Record.ServiceMetadata(request.hostname, port = port, echConfigList = ECH_CONFIG_LIST)
          callback.onRecords(this, last = true, records = listOf(address, metadata))
        }

        override fun cancel() = Unit

        override fun isCanceled() = false
      }
  }

  private companion object {
    private const val HOSTNAME = "ech.test"

    private val LOOPBACK: InetAddress = InetAddress.getByName("127.0.0.1")

    /** An empty `ECHConfigList`. Nothing on API 21 can read it, so its contents don't matter. */
    private val ECH_CONFIG_LIST: ByteString = "0000".decodeHex()
  }
}
