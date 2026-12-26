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
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import de.infix.testBalloon.framework.core.testSuite
import java.io.IOException
import javax.net.ssl.SSLException
import okhttp3.Request

/**
 * What OkHttp does with a certificate chain it should refuse.
 *
 * The five chains come from `test-server`, which mints them at startup: expired, wrong host,
 * self-signed, untrusted root, and a chain missing its intermediate. Each differs from the good
 * one in exactly one way, so a refusal here names a specific defect rather than "something was
 * wrong with the certificate".
 *
 * This gates, and it should. Nothing third-party is in the loop — the image is built from this
 * repository — and OkHttp accepting any of these would be a genuine defect in the published
 * artifact rather than a fact about somebody's server.
 *
 * The positive control matters as much as the negatives: `goodChainIsAccepted` proves the same
 * client, trusting the same CA, does complete a handshake. Without it a broken fixture would
 * make every assertion below pass for the wrong reason.
 */
val BadChainTest by testSuite {
  testFixture { TestServerFixture() } asContextForAll {
    test("goodChainIsAccepted") {
      client.newCall(Request.Builder().url(tlsUrl("/health")).build()).execute().use { response ->
        assertThat(response.code).isEqualTo(200)
      }
    }

    for ((port, chain) in BAD_CHAINS) {
      test("badChainIsRefused $chain") {
        val failure =
          try {
            client.newCall(Request.Builder().url(tlsUrl("/health", port)).build()).execute().use {
              null
            }
          } catch (e: IOException) {
            e
          }

        // An SSLException rather than a specific subclass: which one a client reports for a bad
        // chain is the client's business, and pinning it here would turn a change in OkHttp's error
        // reporting into a failure about certificate validation. That the handshake failed at all
        // is the assertion.
        assertThat(failure, name = "$chain must be refused")
          .isNotNull()
          .isInstanceOf(SSLException::class)
      }
    }
  }
}

/** Each listener that must be refused, by the name of what is wrong with its chain. */
private val BAD_CHAINS =
  mapOf(
    TestServer.EXPIRED_PORT to "expired",
    TestServer.WRONG_HOST_PORT to "wrong-host",
    TestServer.SELF_SIGNED_PORT to "self-signed",
    TestServer.UNTRUSTED_ROOT_PORT to "untrusted-root",
    TestServer.INCOMPLETE_CHAIN_PORT to "incomplete-chain",
  )
