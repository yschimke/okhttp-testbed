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

import java.io.IOException
import okhttp.testbed.containers.NamedGroupsFixture.Companion.CHROME_GROUPS
import okhttp.testbed.containers.NamedGroupsFixture.Companion.SECP256R1
import okhttp.testbed.containers.NamedGroupsFixture.Companion.X25519
import okhttp.testbed.containers.NamedGroupsFixture.Companion.helloRetryRequest
import okhttp.testbed.containers.NamedGroupsFixture.Companion.negotiatedGroup
import okhttp.testbed.containers.NamedGroupsFixture.Companion.offeredGroups
import okhttp.testbed.containers.NamedGroupsFixture.Provider
import okhttp.testbed.containers.NamedGroupsReport.Observation
import okhttp.testbed.containers.NamedGroupsReport.Outcome
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * The same named-group probes on every provider and every JDK in the matrix, recorded side by side
 * for the status site, because the platform is what the answers vary on:
 *
 *  * **By default** JDK 21 offers only classical groups, JDK 25.0.5 and 27 put X25519MLKEM768
 *    first, and Conscrypt decides for itself whatever the JDK. Nothing is configured, so this row
 *    runs on every JDK in the matrix, Java 8 included.
 *  * **Chrome's list** is what a pinned `ConnectionSpec` would send. JSSE drops the names it
 *    doesn't know and needs Java 20 to be told at all; Conscrypt takes it everywhere.
 *  * **An unknown name** in the list shows whether a list pinned today survives a provider that
 *    predates it.
 *
 * Each configuration goes to three listeners: one that takes any group and reports the offer, one
 * that takes only classical groups (does the first ClientHello carry a usable key share, or does
 * the server ask again?), and one that takes only X25519MLKEM768 (is post-quantum key exchange
 * actually reached?).
 *
 * Nothing here is asserted. [NamedGroupsTest] gates on what OkHttp needs from a provider and
 * [NamedGroupsReportTest] states what a pinned list would need from JSSE; this records what each
 * platform did, so a difference between two JDKs reads as a difference rather than a red cell.
 * Probes a platform can't run are recorded as unsupported and skipped.
 */
@Testcontainers
class NamedGroupsMatrixTest {
  private val fixture = NamedGroupsFixture(server)

  @ParameterizedTest(name = "{0}")
  @MethodSource("probes")
  fun probe(probe: Probe) {
    val unsupported = probe.provider.unsupportedReason(configuresGroups = probe.namedGroups != null)
    if (unsupported != null) {
      NamedGroupsReport.record(probe.observation(Outcome.UNSUPPORTED, detail = unsupported))
      assumeTrue(false, unsupported)
    }

    val observation =
      try {
        val report = fixture.report(fixture.client(probe.provider, probe.namedGroups), probe.listener.port)
        probe.observation(
          Outcome.CONNECTED,
          offered = report.offeredGroups(),
          negotiated = report.negotiatedGroup(),
          helloRetryRequest = report.helloRetryRequest(),
        )
      } catch (e: IOException) {
        probe.observation(Outcome.REFUSED, detail = "${e.javaClass.simpleName}: ${e.message.orEmpty()}")
      }

    NamedGroupsReport.record(observation)
  }

  /** test-server's listeners, by what each one accepts. */
  enum class Listener(
    val label: String,
    val port: Int,
  ) {
    ANY("any group", TestServer.TLS13_PORT),
    CLASSICAL("classical only", TestServer.CLASSICAL_PORT),
    POST_QUANTUM("X25519MLKEM768 only", TestServer.PQC_PORT),
  }

  data class Probe(
    val provider: Provider,
    val configuration: String,
    /** Null to leave the provider's default alone. */
    val namedGroups: List<String>?,
    val listener: Listener,
  ) {
    fun observation(
      outcome: Outcome,
      offered: List<String> = emptyList(),
      negotiated: String? = null,
      helloRetryRequest: Boolean? = null,
      detail: String = "",
    ) = Observation(
      provider = provider.label,
      configuration = configuration,
      listener = listener.label,
      outcome = outcome,
      offered = offered,
      negotiated = negotiated,
      helloRetryRequest = helloRetryRequest,
      detail = detail,
    )

    override fun toString() = "${provider.label}, $configuration, ${listener.label}"
  }

  companion object {
    /** The configurations, in the order the site lists them. */
    private val configurations: List<Pair<String, List<String>?>> =
      listOf(
        "default" to null,
        "Chrome's list" to CHROME_GROUPS.toList(),
        "unknown name first" to listOf("FutureGroup", X25519, SECP256R1),
      )

    @JvmStatic
    fun probes(): List<Probe> =
      Provider.values().flatMap { provider ->
        configurations.flatMap { (configuration, namedGroups) ->
          Listener.values().map { listener -> Probe(provider, configuration, namedGroups, listener) }
        }
      }

    @Container
    @JvmStatic
    val server: GenericContainer<*> = TestServer.container()
  }
}
