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
package okhttp.testbed.network

import de.infix.testBalloon.framework.core.TestSession
import de.infix.testBalloon.framework.core.testScope
import org.opentest4j.TestAbortedException

/**
 * Runs every test here in real time, without the `TestScope` TestBalloon supplies by default.
 *
 * That scope fails a test after 60 seconds. The first test of a suite is also the one that waits
 * for its container, which on a cold machine includes building the image, and that is allowed to
 * take longer.
 */
class TestbedSession : TestSession(testConfig = DefaultConfiguration.testScope(isEnabled = false))

/** Skips the test, saying why, unless [condition] holds. */
fun assumeTrue(
  condition: Boolean,
  message: () -> String,
) {
  if (!condition) throw TestAbortedException("Assumption failed: ${message()}")
}
