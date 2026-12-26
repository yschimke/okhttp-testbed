/*
 * Copyright (C) 2024 Square, Inc.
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

import java.security.cert.X509Certificate
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.decodeCertificatePem
import org.testcontainers.containers.GenericContainer

/**
 * A running [TestServer] and the clients that can talk to it.
 *
 * Suites hold one of these for all their tests. The server keeps no state between requests, so no
 * test can affect the next, and starting it per test would pay for the container each time. A
 * suite needing more extends this with its own helpers.
 */
open class TestServerFixture(
  val server: GenericContainer<*> = TestServer.container(),
) : AutoCloseable {
  init {
    server.start()
  }

  /** A client that knows nothing about the fixture, for the plain ports. */
  val plainClient = OkHttpClient()

  /**
   * The fixture's CA, which is minted per container and so has to be fetched rather than pinned.
   *
   * Fetched up front, not on first use: a suite asserting that a call *fails* must not be able to
   * mistake a CA it couldn't fetch for the failure it was looking for.
   */
  val ca: X509Certificate = plainText("/ca.pem").decodeCertificatePem()

  /**
   * Trusts the fixture's CA and nothing else. A real trust manager, through okhttp-tls: verification
   * is the thing under test in most of these suites, so nothing here weakens it.
   */
  val certificates: HandshakeCertificates =
    HandshakeCertificates
      .Builder()
      .addTrustedCertificate(ca)
      .build()

  val client: OkHttpClient = trustingClient()

  fun trustingClient(certificates: HandshakeCertificates = this.certificates): OkHttpClient =
    OkHttpClient
      .Builder()
      .sslSocketFactory(certificates.sslSocketFactory(), certificates.trustManager)
      .build()

  fun plainUrl(
    path: String,
    port: Int = TestServer.PLAIN_PORT,
  ): HttpUrl = "http://${server.host}:${server.getMappedPort(port)}$path".toHttpUrl()

  fun tlsUrl(
    path: String,
    port: Int = TestServer.TLS_PORT,
  ): HttpUrl = "https://${server.host}:${server.getMappedPort(port)}$path".toHttpUrl()

  fun plainText(path: String): String =
    plainClient.newCall(Request.Builder().url(plainUrl(path)).build()).execute().use { response ->
      check(response.code == 200) { "$path is not being served: HTTP ${response.code}" }
      response.body.string()
    }

  override fun close() = server.stop()
}
