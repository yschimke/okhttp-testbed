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

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isIn
import javax.net.ssl.SSLException
import okhttp.testbed.containers.NamedGroupsFixture.Companion.CHROME_GROUPS
import okhttp.testbed.containers.NamedGroupsFixture.Companion.SECP256R1
import okhttp.testbed.containers.NamedGroupsFixture.Companion.X25519
import okhttp.testbed.containers.NamedGroupsFixture.Companion.X25519MLKEM768
import okhttp.testbed.containers.NamedGroupsFixture.Companion.helloRetryRequest
import okhttp.testbed.containers.NamedGroupsFixture.Companion.negotiatedGroup
import okhttp.testbed.containers.NamedGroupsFixture.Companion.offeredGroups
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.testcontainers.containers.GenericContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * Named groups (TLS 1.3 `supported_groups`) chosen by the caller, through a published OkHttp.
 *
 * OkHttp has no named-group setting in any release, so the groups are put on the socket by
 * [NamedGroupsSocketFactory] and OkHttp is handed that factory. `test-server`'s `/tls` reports
 * both halves of what happened: the groups the ClientHello *offered*, and the group the handshake
 * *settled on*. Asserting the offer is exactly the configured list is what makes these tests
 * about the configuration rather than about a provider's defaults.
 *
 * The `pqc` listener accepts X25519MLKEM768 and nothing else, so it supplies the negative control:
 * a client restricted to a classical group must be refused there. Without that, the positive
 * case could pass against a server that was never really restricted.
 *
 * Each provider runs where it can:
 *
 *  * **Conscrypt** sets groups on every JDK and offers X25519MLKEM768, so it covers the
 *    post-quantum handshake itself.
 *  * **JSSE** needs Java 20 for `SSLParameters.setNamedGroups`, and only offers X25519MLKEM768
 *    where the JDK has hybrid key exchange (JEP 527): JDK 25.0.5 and 27 builds do, JDK 21 doesn't.
 *    Its cases here are classical, so they gate on every JDK from 20 up.
 *    What it does with a post-quantum list is [NamedGroupsReportTest]'s question, and whether the
 *    JDK alone reaches the `pqc` listener is [PostQuantumTest]'s.
 */
@Testcontainers
class NamedGroupsTest {
  private val fixture = NamedGroupsFixture(server)

  @Test
  fun conscryptNegotiatesPostQuantum() {
    val report = fixture.report(fixture.conscryptClient(X25519MLKEM768), TestServer.PQC_PORT)

    assertThat(report.offeredGroups(), name = "offered").containsExactly(X25519MLKEM768)
    assertThat(report.negotiatedGroup(), name = "negotiated").isEqualTo(X25519MLKEM768)
  }

  /** Conscrypt offers the hybrid by default, so offering only classical groups proves the setting applied. */
  @Test
  fun conscryptOffersOnlyTheConfiguredGroups() {
    val report = fixture.report(fixture.conscryptClient(X25519, SECP256R1), TestServer.TLS13_PORT)

    assertThat(report.offeredGroups(), name = "offered").containsExactly("X25519", "CurveP256")
    assertThat(report.negotiatedGroup(), name = "negotiated").isEqualTo("X25519")
  }

  @Test
  fun conscryptClassicalOnlyIsRefusedByPostQuantumServer() {
    val client = fixture.conscryptClient(X25519)

    assertThrows<SSLException> {
      fixture.report(client, TestServer.PQC_PORT)
    }
  }

  /**
   * The control for [NamedGroupsReportTest]'s round-trip question. Conscrypt, like Chrome, sends a
   * second key share for X25519 beside the hybrid, so a server that hasn't adopted X25519MLKEM768
   * still answers the first ClientHello. If this fails, the fixture's HelloRetryRequest flag is
   * wrong, and the JSSE answer can't be trusted either.
   */
  @Test
  fun conscryptPostQuantumFirstNeedsNoRetryAgainstAClassicalServer() {
    val report = fixture.report(fixture.conscryptClient(*CHROME_GROUPS), TestServer.CLASSICAL_PORT)

    assertThat(report.offeredGroups(), name = "offered").containsExactly(X25519MLKEM768, "X25519", "CurveP256", "CurveP384")
    assertThat(report.negotiatedGroup(), name = "negotiated").isEqualTo("X25519")
    assertThat(report.helloRetryRequest(), name = "helloRetryRequest").isEqualTo(false)
  }

  @Test
  fun jsseOffersOnlyTheConfiguredGroups() {
    val report = fixture.report(fixture.jsseClient(SECP256R1, X25519), TestServer.TLS13_PORT)

    // Order too: the client's preference is the order it was configured in. Which of them is used
    // is the server's choice, not the client's: JSSE sends a key share for both, and Go takes X25519.
    assertThat(report.offeredGroups(), name = "offered").containsExactly("CurveP256", "X25519")
    assertThat(report.negotiatedGroup(), name = "negotiated").isIn("CurveP256", "X25519")
  }

  @Test
  fun jsseClassicalOnlyIsRefusedByPostQuantumServer() {
    val client = fixture.jsseClient(X25519)

    assertThrows<SSLException> {
      fixture.report(client, TestServer.PQC_PORT)
    }
  }

  companion object {
    /** One container for the class: every case here reads, and none can affect the next. */
    @Container
    @JvmStatic
    val server: GenericContainer<*> = TestServer.container()
  }
}
