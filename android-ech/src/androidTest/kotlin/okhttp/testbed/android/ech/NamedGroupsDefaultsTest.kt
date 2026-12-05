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

import android.content.pm.PackageManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.net.InetAddress
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The named groups (TLS 1.3 `supported_groups`) this Android release offers by default, through an
 * OkHttp client with nothing configured, and the group it ends up using.
 *
 * The fixture's origin accepts every group Go implements, X25519MLKEM768 included, so whatever is
 * negotiated is the platform's own first choice. Nothing is asserted: which release first offers
 * post-quantum key exchange is the finding, recorded per emulator API level for the status site's
 * PQC page beside the JDK and Conscrypt rows. A refusal is recorded as well; below Android 10 there
 * is no TLS 1.3 to offer any group in, and the fixture accepts nothing older.
 *
 * `ct-opt-out.test` is used because the network security config already trusts the fixture CA for
 * it, without CT. The platform's trust store is left alone, as an app's would be.
 */
class NamedGroupsDefaultsTest {
  @Test
  fun recordsThePlatformDefault() {
    val arguments = InstrumentationRegistry.getArguments()
    assumeTrue("requires the host-side TLS fixture", arguments.getString("namedGroups") == "true")

    val client =
      OkHttpClient
        .Builder()
        .dns(Dns { listOf(InetAddress.getByName("127.0.0.1")) })
        .build()

    val observation =
      try {
        client
          .newCall(Request.Builder().url("https://$HOSTNAME:$FIXTURE_PORT/tls").build())
          .execute()
          .use { response ->
            val body = response.body.string()
            AndroidNamedGroupsReport.Observation(
              outcome = "connected",
              offered = offeredGroups(body),
              negotiated = Regex("\"group\":\"([^\"]*)\"").find(body)?.groupValues?.get(1),
              helloRetryRequest = Regex("\"helloRetryRequest\":(true|false)").find(body)?.groupValues?.get(1)?.toBoolean(),
              detail = "HTTP ${response.code}",
            )
          }
      } catch (e: IOException) {
        AndroidNamedGroupsReport.Observation(outcome = "refused", detail = "${e.javaClass.simpleName}: ${e.message.orEmpty()}")
      }

    AndroidNamedGroupsReport.write(observation, conscryptModuleVersion())
  }

  private fun offeredGroups(body: String): List<String> {
    val array = Regex("\"supportedCurves\":\\[([^\\]]*)]").find(body)?.groupValues?.get(1).orEmpty()
    return Regex("\"([^\"]*)\"").findAll(array).map { it.groupValues[1] }.toList()
  }

  /**
   * The Conscrypt mainline module's version, which is what actually decides the groups from
   * Android 10: the module updates through Google Play independently of the API level. Empty where
   * there is no module (before Android 10) or it isn't visible to this package.
   */
  private fun conscryptModuleVersion(): String {
    if (Build.VERSION.SDK_INT < 29) return ""
    return try {
      val packageManager = InstrumentationRegistry.getInstrumentation().targetContext.packageManager
      val info = packageManager.getPackageInfo("com.android.conscrypt", PackageManager.MATCH_APEX)
      info.longVersionCode.toString()
    } catch (_: PackageManager.NameNotFoundException) {
      ""
    }
  }

  private companion object {
    private const val FIXTURE_PORT = 8443
    private const val HOSTNAME = "ct-opt-out.test"
  }
}
