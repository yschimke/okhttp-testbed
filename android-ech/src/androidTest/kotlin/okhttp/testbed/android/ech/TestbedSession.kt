/*
 * Copyright (c) 2026 OkHttp Authors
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

import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.TestSession
import de.infix.testBalloon.framework.core.disable
import de.infix.testBalloon.framework.core.testScope

/**
 * Runs every test here in real time, without the `TestScope` TestBalloon supplies by default.
 *
 * That scope fails a test after 60 seconds, and OkHttp's own timeouts are the ones that should end
 * a slow call on an emulator.
 */
class TestbedSession : TestSession(testConfig = DefaultConfiguration.testScope(isEnabled = false))

/**
 * Skips the tests this configures unless [condition] holds.
 *
 * Decided before anything runs, unlike a JUnit assumption: on Android, TestBalloon reports a test
 * that gives up partway as failed. [CertificateTransparencyTest] has to give up partway, which is
 * why it is the one suite here still on JUnit 4.
 */
fun TestConfig.onlyIf(condition: Boolean): TestConfig = if (condition) this else disable()
