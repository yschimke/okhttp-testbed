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

import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import org.mockserver.client.MockServerClient
import org.mockserver.configuration.Configuration
import org.mockserver.logging.MockServerLogger
import org.mockserver.model.HttpRequest.request
import org.mockserver.model.HttpResponse.response
import org.mockserver.socket.tls.KeyStoreFactory
import org.testcontainers.mockserver.MockServerContainer
import org.testcontainers.utility.DockerImageName

/**
 * A running MockServer that answers `/person?name=peter`, one per suite.
 *
 * One client per suite as well: closing a [MockServerClient] stops the server it is talking to, so a
 * test that closed its own would leave none for the next.
 */
class MockServerFixture : AutoCloseable {
  val mockServer: MockServerContainer = MockServerContainer(MOCKSERVER_IMAGE).apply { start() }

  val mockServerClient: MockServerClient =
    MockServerClient(mockServer.host, mockServer.serverPort).apply { answerPerson() }

  override fun close() {
    mockServerClient.close()
    mockServer.stop()
  }

  companion object {
    // MockServer's client refuses to talk to a server whose major.minor version differs,
    // so the image tag comes from the same catalog entry as the client dependency rather
    // than being pinned separately here. The build sets this property.
    private val MOCKSERVER_VERSION: String =
      checkNotNull(System.getProperty("mockserver.version")) {
        "mockserver.version is not set — run these tests through Gradle, which supplies it " +
          "from gradle/libs.versions.toml"
      }

    val MOCKSERVER_IMAGE: DockerImageName =
      DockerImageName
        .parse("mockserver/mockserver")
        .withTag("mockserver-$MOCKSERVER_VERSION")

    fun OkHttpClient.Builder.trustMockServer(): OkHttpClient.Builder =
      apply {
        val keyStoreFactory = KeyStoreFactory(Configuration.configuration(), MockServerLogger())

        val socketFactory = keyStoreFactory.sslContext().socketFactory

        val trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trustManagerFactory.init(keyStoreFactory.loadOrCreateKeyStore())
        val trustManager = trustManagerFactory.trustManagers.first() as X509TrustManager

        sslSocketFactory(socketFactory, trustManager)
      }

    fun MockServerClient.answerPerson() {
      `when`(
        request()
          .withPath("/person")
          .withQueryStringParameter("name", "peter"),
      ).respond(response().withBody("Peter the person!"))
    }
  }
}
