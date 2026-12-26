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

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.isEqualTo
import de.infix.testBalloon.framework.core.testSuite
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import okhttp.testbed.containers.MockServerFixture.Companion.trustMockServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okio.buffer
import okio.source
import org.mockserver.configuration.Configuration
import org.mockserver.logging.MockServerLogger
import org.mockserver.socket.tls.KeyStoreFactory

val BasicProxyTest by testSuite {
  testFixture { MockServerFixture() } asContextForAll {
    test("testOkHttpDirect") {
      val client = OkHttpClient()

      val response =
        client
          .newCall(
            Request((mockServer.endpoint + "/person?name=peter").toHttpUrl()),
          ).execute()

      assertThat(response.body.string()).contains("Peter the person")
      assertThat(response.protocol).isEqualTo(Protocol.HTTP_1_1)
    }

    test("testOkHttpProxied") {
      val client =
        OkHttpClient
          .Builder()
          .proxy(Proxy(Proxy.Type.HTTP, mockServerClient.remoteAddress()))
          .build()

      val response =
        client
          .newCall(
            Request((mockServer.endpoint + "/person?name=peter").toHttpUrl()),
          ).execute()

      assertThat(response.body.string()).contains("Peter the person")
    }

    test("testOkHttpSecureDirect") {
      val client =
        OkHttpClient
          .Builder()
          .trustMockServer()
          .build()

      val response =
        client
          .newCall(
            Request((mockServer.secureEndpoint + "/person?name=peter").toHttpUrl()),
          ).execute()

      assertThat(response.body.string()).contains("Peter the person")
      assertThat(response.protocol).isEqualTo(Protocol.HTTP_2)
    }

    test("testOkHttpSecureProxiedHttp1") {
      val client =
        OkHttpClient
          .Builder()
          .trustMockServer()
          .proxy(Proxy(Proxy.Type.HTTP, mockServerClient.remoteAddress()))
          .protocols(listOf(Protocol.HTTP_1_1))
          .build()

      val response =
        client
          .newCall(
            Request((mockServer.secureEndpoint + "/person?name=peter").toHttpUrl()),
          ).execute()

      assertThat(response.body.string()).contains("Peter the person")
      assertThat(response.protocol).isEqualTo(Protocol.HTTP_1_1)
    }

    test("testUrlConnectionDirect") {
      val url = URI(mockServer.endpoint + "/person?name=peter").toURL()

      val connection = url.openConnection() as HttpURLConnection

      assertThat(
        connection.inputStream
          .source()
          .buffer()
          .readUtf8(),
      ).contains("Peter the person")
    }

    test("testUrlConnectionPlaintextProxied") {
      val proxy =
        Proxy(
          Proxy.Type.HTTP,
          mockServerClient.remoteAddress(),
        )

      val url = URI(mockServer.endpoint + "/person?name=peter").toURL()

      val connection = url.openConnection(proxy) as HttpURLConnection

      assertThat(
        connection.inputStream
          .source()
          .buffer()
          .readUtf8(),
      ).contains("Peter the person")
    }

    test("testUrlConnectionSecureDirect") {
      val keyStoreFactory = KeyStoreFactory(Configuration.configuration(), MockServerLogger())
      HttpsURLConnection.setDefaultSSLSocketFactory(keyStoreFactory.sslContext().socketFactory)

      val url = URI(mockServer.secureEndpoint + "/person?name=peter").toURL()

      val connection = url.openConnection() as HttpURLConnection

      assertThat(
        connection.inputStream
          .source()
          .buffer()
          .readUtf8(),
      ).contains("Peter the person")
    }

    test("testUrlConnectionSecureProxied") {
      val keyStoreFactory = KeyStoreFactory(Configuration.configuration(), MockServerLogger())
      HttpsURLConnection.setDefaultSSLSocketFactory(keyStoreFactory.sslContext().socketFactory)

      val proxy =
        Proxy(
          Proxy.Type.HTTP,
          mockServerClient.remoteAddress(),
        )

      val url = URI(mockServer.secureEndpoint + "/person?name=peter").toURL()

      val connection = url.openConnection(proxy) as HttpURLConnection

      assertThat(
        connection.inputStream
          .source()
          .buffer()
          .readUtf8(),
      ).contains("Peter the person")
    }
  }
}
