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

import java.lang.reflect.Method
import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.conscrypt.Conscrypt

/**
 * An [SSLSocketFactory] that restricts every socket it creates to [namedGroups], the TLS 1.3
 * `supported_groups` offered in the ClientHello, in preference order.
 *
 * This is how a caller selects post-quantum key exchange with a *published* OkHttp, which has no
 * named-group setting of its own: OkHttp accepts any socket factory through
 * `OkHttpClient.Builder.sslSocketFactory`, and the groups are fixed on the socket before OkHttp
 * configures the rest of the handshake. It is also the comparison point for OkHttp's own
 * `ConnectionSpec.namedGroups`, proposed in lysine-dev/okhttp#9517: both should put the same
 * groups on the wire.
 *
 * Two ways to set them, by provider:
 *
 *  * **Conscrypt** sockets take `Conscrypt.setNamedGroups`, which works on every JDK.
 *  * **JSSE** sockets take `SSLParameters.setNamedGroups`, which arrived in Java 20. The suites
 *    compile for Java 8, so it is called reflectively; [jdkSupported] says whether it exists.
 *
 * A socket neither path can configure fails loudly rather than being handed back unchanged: a
 * test asserting on the groups would otherwise be asserting on the provider's defaults.
 */
class NamedGroupsSocketFactory(
  private val delegate: SSLSocketFactory,
  private val namedGroups: List<String>,
) : SSLSocketFactory() {
  override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

  override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

  override fun createSocket(): Socket = configure(delegate.createSocket())

  override fun createSocket(
    socket: Socket,
    host: String,
    port: Int,
    autoClose: Boolean,
  ): Socket = configure(delegate.createSocket(socket, host, port, autoClose))

  override fun createSocket(
    host: String,
    port: Int,
  ): Socket = configure(delegate.createSocket(host, port))

  override fun createSocket(
    host: String,
    port: Int,
    localHost: InetAddress,
    localPort: Int,
  ): Socket = configure(delegate.createSocket(host, port, localHost, localPort))

  override fun createSocket(
    host: InetAddress,
    port: Int,
  ): Socket = configure(delegate.createSocket(host, port))

  override fun createSocket(
    address: InetAddress,
    port: Int,
    localAddress: InetAddress,
    localPort: Int,
  ): Socket = configure(delegate.createSocket(address, port, localAddress, localPort))

  private fun configure(socket: Socket): Socket {
    val sslSocket = socket as SSLSocket
    val groups = namedGroups.toTypedArray()
    when {
      Conscrypt.isConscrypt(sslSocket) -> {
        Conscrypt.setNamedGroups(sslSocket, groups)
      }

      setNamedGroups != null -> {
        val parameters = sslSocket.sslParameters
        setNamedGroups.invoke(parameters, groups)
        sslSocket.sslParameters = parameters
      }

      else -> {
        throw UnsupportedOperationException(
          "${sslSocket.javaClass.name} on Java ${System.getProperty("java.specification.version")} " +
            "has no way to set named groups",
        )
      }
    }
    return sslSocket
  }

  companion object {
    /** `SSLParameters.setNamedGroups(String[])`, Java 20+. */
    private val setNamedGroups: Method? =
      try {
        SSLParameters::class.java.getMethod("setNamedGroups", Array<String>::class.java)
      } catch (_: NoSuchMethodException) {
        null
      }

    /** True if JSSE sockets can be configured here: the running JDK is 20 or newer. */
    val jdkSupported: Boolean
      get() = setNamedGroups != null
  }
}
