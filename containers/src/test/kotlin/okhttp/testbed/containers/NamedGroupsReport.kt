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

import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * What each TLS provider on this platform puts in `supported_groups`, and what that buys it, for
 * the status site's named-groups table.
 *
 * Same shape of reasoning as [TlsPolicyReport]: these are facts about the JDK and the provider, and
 * the axis they vary on is the platform, so the run records them rather than judging them. The
 * CI matrix supplies the platforms; the page puts the rows side by side.
 */
object NamedGroupsReport {
  private val reportPath: String? = System.getProperty("testbed.namedgroups.report")

  private val task: String = System.getProperty("testbed.task", "postQuantumTest")

  private val observations = linkedMapOf<String, Observation>()

  /** How a probe ended. Not a verdict: a post-quantum-only server refusing x25519 is correct. */
  enum class Outcome(
    val json: String,
  ) {
    CONNECTED("connected"),
    REFUSED("refused"),

    /** The provider can't do what the probe asks on this platform, so nothing was sent. */
    UNSUPPORTED("unsupported"),
  }

  data class Observation(
    val provider: String,
    val configuration: String,
    val listener: String,
    val outcome: Outcome,
    val offered: List<String> = emptyList(),
    val negotiated: String? = null,
    val helloRetryRequest: Boolean? = null,
    val detail: String = "",
  )

  @Synchronized
  fun record(observation: Observation) {
    observations["${observation.provider}/${observation.configuration}/${observation.listener}"] = observation
    write()
  }

  private fun write() {
    val path = reportPath ?: return

    val body =
      observations.values.joinToString(",\n") { o ->
        "    {" +
          "\"provider\": ${o.provider.json()}, " +
          "\"configuration\": ${o.configuration.json()}, " +
          "\"listener\": ${o.listener.json()}, " +
          "\"outcome\": ${o.outcome.json.json()}, " +
          "\"offered\": [${o.offered.joinToString(", ") { it.json() }}], " +
          "\"negotiated\": ${o.negotiated?.json() ?: "null"}, " +
          "\"helloRetryRequest\": ${o.helloRetryRequest ?: "null"}, " +
          "\"detail\": ${o.detail.json()}" +
          "}"
      }

    File(path).apply {
      parentFile?.mkdirs()
      writeText(
        """
        |{
        |  "task": ${task.json()},
        |  "recordedAt": ${Instant.now().truncatedTo(ChronoUnit.SECONDS).toString().json()},
        |  "javaVersion": ${System.getProperty("java.version").orEmpty().json()},
        |  "javaVendor": ${System.getProperty("java.vm.name").orEmpty().json()},
        |  "conscryptVersion": ${NamedGroupsFixture.conscryptVersion.json()},
        |  "observations": [
        |$body
        |  ]
        |}
        """.trimMargin() + "\n",
      )
    }
  }

  /** As in [TlsPolicyReport]: enough escaping for identifiers, and no dependency to carry. */
  private fun String.json(): String {
    val escaped =
      buildString(length + 2) {
        for (char in this@json) {
          when {
            char == '"' -> append("\\\"")
            char == '\\' -> append("\\\\")
            char == '\n' -> append("\\n")
            char == '\r' -> append("\\r")
            char == '\t' -> append("\\t")
            char < ' ' -> append("\\u%04x".format(char.code))
            else -> append(char)
          }
        }
      }
    return "\"$escaped\""
  }
}
