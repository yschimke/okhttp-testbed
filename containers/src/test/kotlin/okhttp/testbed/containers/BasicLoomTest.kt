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
import assertk.assertions.isEmpty
import assertk.assertions.isNotEmpty
import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.disable
import de.infix.testBalloon.framework.core.testSuite
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import okhttp.testbed.containers.MockServerFixture.Companion.trustMockServer
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Whether OkHttp pins the carrier of a virtual thread it runs on.
 *
 * Virtual threads arrived in 21, so below that there is nothing to ask. Suites run one at a time
 * unless a module configures otherwise, which this one relies on: it takes over `System.out`.
 */
val BasicLoomTest by testSuite(testConfig = if (javaVersion >= 21) TestConfig else TestConfig.disable()) {
  // Use mock server so we are strictly testing OkHttp client only in this test.
  // We should test MockWebServer later.
  val server = testFixture { MockServerFixture() }

  testFixture { LoomFixture() } closeWith { checkForPinning() } asContextForEach {
    test("testHttpsRequest") {
      val mockServer = server().mockServer

      val results =
        (1..20).map {
          executor.submit {
            val response =
              client.newCall(Request((mockServer.secureEndpoint + "/person?name=peter").toHttpUrl())).execute()

            val body = response.body.string()
            assertThat(body).contains("Peter the person")
          }
        }

      results.forEach {
        it.get()
      }
    }
  }
}

private val javaVersion: Int
  get() = System.getProperty("java.specification.version").removePrefix("1.").toInt()

private class LoomFixture {
  private val capturedOut = ByteArrayOutputStream()

  private val systemOut = System.out

  val client: OkHttpClient

  val executor: ExecutorService

  init {
    assertThat(System.getProperty("jdk.tracePinnedThreads")).isNotEmpty()

    client =
      OkHttpClient
        .Builder()
        .trustMockServer()
        .dispatcher(Dispatcher(newVirtualThreadPerTaskExecutor()))
        .build()

    executor = newVirtualThreadPerTaskExecutor()

    // Capture non-deterministic but probable sysout warnings of pinned threads
    // https://docs.oracle.com/en/java/javase/21/core/virtual-threads.html
    System.setOut(PrintStream(capturedOut))
  }

  /** Runs when the test finishes, and fails it if anything was reported as pinned. */
  fun checkForPinning() {
    System.setOut(systemOut)
    assertThat(capturedOut.toString()).isEmpty()
  }

  private fun newVirtualThreadPerTaskExecutor(): ExecutorService =
    Executors::class.java.getMethod("newVirtualThreadPerTaskExecutor").invoke(null) as ExecutorService
}
