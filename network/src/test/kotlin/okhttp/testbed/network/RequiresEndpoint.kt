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
package okhttp.testbed.network

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.aroundEachTest

/**
 * The servers a test needs in order to say anything.
 *
 * On a suite it applies to every test in it; on a test it adds to whatever the suite declared.
 * If any of them fails its probe the test is skipped with the reason attached, rather than failed
 * — a server that is gone is not a result about OkHttp.
 *
 * Declare what the test *depends on*, not everything it touches. `EchTest` reaches four names
 * under `tls-ech.dev`, but one server stands behind them.
 */
fun TestConfig.requires(vararg endpoints: Endpoint): TestConfig =
  aroundEachTest { action ->
    endpoints.forEach(::assumeAvailable)
    action()
  }

/**
 * Skips the test unless [endpoint] passes its [Preflight].
 *
 * The skip lands in the JUnit XML as a skipped case, so it reaches the status page through the
 * machinery already there, with no new file format and no change to how results are collected.
 */
fun assumeAvailable(endpoint: Endpoint) {
  val result = Preflight.check(endpoint)
  assumeTrue(result.up) {
    "${endpoint.server} (${endpoint.operator}) is unavailable: ${result.detail}. " +
      "Probed ${endpoint.probe.target}."
  }
}
