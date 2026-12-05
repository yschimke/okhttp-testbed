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
import okhttp.testbed.containers.NamedGroupsFixture.Companion.CHROME_GROUPS
import okhttp.testbed.containers.NamedGroupsFixture.Companion.SECP256R1
import okhttp.testbed.containers.NamedGroupsFixture.Companion.X25519
import okhttp.testbed.containers.NamedGroupsFixture.Companion.X25519MLKEM768
import okhttp.testbed.containers.NamedGroupsFixture.Companion.helloRetryRequest
import okhttp.testbed.containers.NamedGroupsFixture.Companion.negotiatedGroup
import okhttp.testbed.containers.NamedGroupsFixture.Companion.offeredGroups
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.testcontainers.containers.GenericContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * What it would cost OkHttp to pin a post-quantum named-group list in a well-known
 * `ConnectionSpec`, on the JDK's own JSSE. lysine-dev/okhttp#9517 adds the setting; whether
 * `RESTRICTED_TLS` should carry Chrome's list depends on these answers.
 *
 * Each case asserts the outcome a pinned list would need, so a failure is the finding:
 *
 *  * **No extra round trip.** Chrome sends a key share for X25519 beside the hybrid, so a server
 *    that hasn't adopted X25519MLKEM768 answers the first ClientHello. If JSSE sent a share for
 *    its first group only, every such server would cost it a HelloRetryRequest. Conscrypt's answer
 *    to the same question is [NamedGroupsTest]'s control, and gates.
 *  * **An unknown name is harmless.** A list pinned in OkHttp outlives the JDKs it runs on. A JDK
 *    without hybrid key exchange doesn't know X25519MLKEM768, and none know a group named after
 *    them; either should be dropped from the offer rather than failing the connection.
 *
 * Probed by hand on 2026-12-04 against this fixture: JDK 21 drops the unknown names; JDK 25.0.5
 * and 27 offer the hybrid first and send an X25519 share beside it, so neither needs a retry.
 *
 * These are facts about the JDK under test, not defects here, so this runs in the non-gating
 * `postQuantumTest` task beside [PostQuantumTest] and its results are read across the JDK matrix.
 */
@Testcontainers
class NamedGroupsReportTest {
  private val fixture = NamedGroupsFixture(server)

  @Test
  fun jssePostQuantumFirstNeedsNoRetryAgainstAClassicalServer() {
    val report = fixture.report(fixture.jsseClient(*CHROME_GROUPS), TestServer.CLASSICAL_PORT)

    // A JDK without hybrid key exchange drops it from the offer, and the question doesn't arise.
    assumeTrue(
      X25519MLKEM768 in report.offeredGroups(),
      "this JDK doesn't offer $X25519MLKEM768: offered ${report.offeredGroups()}",
    )
    assertThat(report.negotiatedGroup(), name = "negotiated").isEqualTo("X25519")
    assertThat(report.helloRetryRequest(), name = "helloRetryRequest").isEqualTo(false)
  }

  /** Chrome's list on any JDK from 20: the hybrid is offered where it's known and skipped elsewhere. */
  @Test
  fun jsseToleratesPostQuantumInTheList() {
    val report = fixture.report(fixture.jsseClient(*CHROME_GROUPS), TestServer.TLS13_PORT)

    assertThat(report.offeredGroups().filter { it != X25519MLKEM768 }, name = "offered, classical")
      .containsExactly("X25519", "CurveP256", "CurveP384")
  }

  @Test
  fun jsseToleratesAGroupNobodyKnows() {
    val report = fixture.report(fixture.jsseClient(FUTURE_GROUP, X25519, SECP256R1), TestServer.TLS13_PORT)

    assertThat(report.offeredGroups(), name = "offered").containsExactly("X25519", "CurveP256")
    assertThat(report.negotiatedGroup(), name = "negotiated").isEqualTo("X25519")
  }

  companion object {
    /** A name no provider implements, standing in for whatever is standardised next. */
    private const val FUTURE_GROUP = "FutureGroup"

    @Container
    @JvmStatic
    val server: GenericContainer<*> = TestServer.container()
  }
}
