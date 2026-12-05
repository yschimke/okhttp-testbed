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
package okhttp.testbed.android.ech

import android.os.Build
import android.util.Log
import androidx.test.platform.io.PlatformTestStorageRegistry
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The Android platform's default named groups, in the same shape as the containers suite's
 * `namedgroups-*.json`, so the status site lists Android releases beside the JDKs.
 */
object AndroidNamedGroupsReport {
  data class Observation(
    val outcome: String,
    val offered: List<String> = emptyList(),
    val negotiated: String? = null,
    val helloRetryRequest: Boolean? = null,
    val detail: String = "",
  )

  fun write(
    observation: Observation,
    conscryptModuleVersion: String,
  ) {
    val o = observation
    try {
      PlatformTestStorageRegistry
        .getInstance()
        .openOutputFile("namedgroups.json")
        .bufferedWriter()
        .use {
          it.write(
            """
            |{
            |  "task": "connectedAndroidTest",
            |  "recordedAt": ${timestamp().json()},
            |  "javaVersion": ${"Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})".json()},
            |  "javaVendor": "Android Runtime",
            |  "conscryptVersion": ${conscryptModuleVersion.json()},
            |  "observations": [
            |    {"provider": "Android platform", "configuration": "default", "listener": "any group", "outcome": ${o.outcome.json()}, "offered": [${o.offered.joinToString(", ") { name -> name.json() }}], "negotiated": ${o.negotiated?.json() ?: "null"}, "helloRetryRequest": ${o.helloRetryRequest ?: "null"}, "detail": ${o.detail.json()}}
            |  ]
            |}
            """.trimMargin() + "\n",
          )
        }
    } catch (e: IOException) {
      Log.w("AndroidNamedGroups", "Failed to write namedgroups.json", e)
    }
  }

  private fun timestamp(): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
      .apply { timeZone = TimeZone.getTimeZone("UTC") }
      .format(Date())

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
