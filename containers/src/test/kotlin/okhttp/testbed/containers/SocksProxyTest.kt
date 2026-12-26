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
import de.infix.testBalloon.framework.core.testSuite
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Proxy.Type.SOCKS
import okhttp.testbed.containers.MockServerFixture.Companion.MOCKSERVER_IMAGE
import okhttp.testbed.containers.MockServerFixture.Companion.answerPerson
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.mockserver.client.MockServerClient
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.testcontainers.mockserver.MockServerContainer
import org.testcontainers.utility.DockerImageName

val SocksProxyTest by testSuite {
  testFixture { SocksFixture() } asContextForAll {
    test("testLocal") {
      MockServerClient(mockServer.host, mockServer.serverPort).use { mockServerClient ->
        mockServerClient.answerPerson()

        val client =
          OkHttpClient
            .Builder()
            .proxy(Proxy(SOCKS, InetSocketAddress(socks5Proxy.host, socks5Proxy.firstMappedPort)))
            .build()

        val response =
          client
            .newCall(
              Request("http://mockserver:1080/person?name=peter".toHttpUrl()),
            ).execute()

        assertThat(response.body.string()).contains("Peter the person")
      }
    }
  }
}

private val SOCKS5_PROXY: DockerImageName =
  DockerImageName
    .parse("serjs/go-socks5-proxy")
    .withTag("v0.0.3")

/** MockServer and a SOCKS proxy on one network, where the proxy can resolve `mockserver`. */
private class SocksFixture : AutoCloseable {
  private val network: Network = Network.newNetwork()

  val mockServer: MockServerContainer =
    MockServerContainer(MOCKSERVER_IMAGE)
      .withNetwork(network)
      .withNetworkAliases("mockserver")

  val socks5Proxy =
    GenericContainer(SOCKS5_PROXY)
      .withNetwork(network)
      .withExposedPorts(1080)

  init {
    mockServer.start()
    socks5Proxy.start()
  }

  override fun close() {
    socks5Proxy.stop()
    mockServer.stop()
    network.close()
  }
}
