plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.testballoon)
}

// The version of OkHttp under test. Override to check a release candidate or a snapshot:
//   ./gradlew test -PokhttpVersion=5.6.0-SNAPSHOT
val okhttpVersion =
  providers
    .gradleProperty("okhttpVersion")
    .getOrElse(libs.versions.okhttp.get())

// A snapshot has to be re-resolved every run. Gradle caches changing modules for 24 hours,
// and the daily job restores the dependency cache from the previous run, so without this a
// run can quietly test yesterday's build under today's name — exactly the failure mode a
// daily snapshot run exists to avoid. Releases are immutable, so this only applies to
// snapshots and leaves the normal build's caching alone.
if (okhttpVersion.endsWith("-SNAPSHOT")) {
  configurations.configureEach {
    resolutionStrategy.cacheChangingModulesFor(0, "seconds")
  }
}

// `Dns.Record` and `DnsOverHttps.Builder.includeServiceMetadata` arrived in 5.5.0, so the suite
// that asks what an `HTTPS` record's parameters mean cannot compile against anything earlier.
// Left out of the source set entirely below that, exactly as the network module does it: these
// suites have to build against whatever version the testbed is pointed at.
val serviceMetadataVersion = listOf(5, 5, 0)

val supportsServiceMetadata =
  okhttpVersion
    .substringBefore("-")
    .split(".")
    .mapNotNull(String::toIntOrNull)
    .let { version ->
      version.size == serviceMetadataVersion.size &&
        version.zip(serviceMetadataVersion).firstNotNullOfOrNull { (a, b) -> (a - b).takeIf { it != 0 } } ?: 0 >= 0
    }

sourceSets {
  test {
    kotlin {
      if (!supportsServiceMetadata) {
        exclude("**/SvcParamTest.kt")
      }
    }
  }
}

if (!supportsServiceMetadata) {
  logger.lifecycle("Skipping SvcParamTest: OkHttp $okhttpVersion predates Dns.Record")
}

tasks.withType<Test>().configureEach {
  // Single source of truth for the MockServer version: the container image tag is
  // derived from it, so the client and the server can't drift apart.
  systemProperty("mockserver.version", libs.versions.mockserver.get())

  // Same rule for a different reason. Nothing on the classpath has to agree with go-httpbin,
  // but test-server's compose stack runs the same image for a deployment — so the tag lives in
  // the catalogue and both read it from there. checkImagePins holds the compose file to it.
  systemProperty("gohttpbin.version", libs.versions.gohttpbin.get())

  // BadChainTest builds test-server's image rather than pulling one, so it needs the build
  // context. Supplied here rather than reached for with a relative path, which would depend on
  // the working directory the tests happen to run in.
  systemProperty("testbed.testServerDir", rootProject.layout.projectDirectory.dir("test-server").asFile.absolutePath)

  // The same for the ECH fixture's Go source, which SvcParamTest builds in `doh` mode for its
  // resolver. The directory rather than a project dependency: `ech-fixture`'s Kotlin targets a
  // newer JDK than these suites compile for, and all that is needed here is the Go.
  systemProperty(
    "testbed.echFixtureDir",
    rootProject.layout.projectDirectory.dir("ech-fixture/src/main/resources/ech-fixture").asFile.absolutePath,
  )
}

// Which suites a task runs is decided by name, not by class file: a TestBalloon suite isn't a class,
// and `include("**/X.class")` on a Test task has no effect on it. `↘` separates a suite from what is
// in it, so this is everything inside each suite named.
fun suites(vararg names: String): List<String> = names.map { "okhttp.testbed.containers.$it↘*" }

// BasicLoomTest reports on OkHttp rather than on this repository: it asserts that no
// virtual thread pins its carrier, which today it does — Http2Connection.newStream holds
// a monitor across Http2Writer.flush's blocking write. That is a true finding about the
// published artifact on JDK 21 (JEP 491 removes the pinning on 24+), not a broken test,
// so the assertion stands as written and the result is recorded in the JUnit XML. The
// status collector classifies that predicted failure as expected only before JDK 24, and
// this task doesn't fail the build. Every other suite stays fatal, which is what caught
// the MockServer version mismatch.
val loomSuites = suites("BasicLoomTest")

// HostileRetryTest asks how many times OkHttp sends a request the server killed under it. The
// answer is a fact about OkHttp's retry policy, not a defect here, so it records rather than
// gates — the same category as loomTest. HostileResponseTest, which asserts only that a
// malformed response fails at all, stays fatal.
val hostileSuites = suites("HostileRetryTest")

// PostQuantumTest asserts the capability we want rather than today's expected failure. Whether the
// JDK offers X25519MLKEM768 depends on the build (JDK 21 doesn't; the JDK 25.0.5 and 27 builds
// probed do), so keep the finding visible in JUnit without making the containers build red.
// NamedGroupsReportTest is the same kind of question, about what a pinned post-quantum
// named-group list would cost on the JDK's own JSSE: a fact to read across the JDK matrix.
// NamedGroupsMatrixTest asserts nothing; it records each provider's offer on this JDK for the
// site's side-by-side table, which is why it writes namedgroups-postQuantumTest.json.
val postQuantumSuites = suites("PostQuantumTest", "NamedGroupsReportTest", "NamedGroupsMatrixTest")

// MockServer is the one thing on this classpath that isn't Java 8 bytecode: the client's own
// classes are compiled for 17, so on an older test JDK every suite that touches it fails when it
// first loads one. BasicLoomTest uses it too, but has a task of its own that needs 21 anyway.
//
// The alternative to excluding them is not running this module below 17 at all, which would
// give up the suites that have nothing to do with MockServer. go-httpbin, the bad chains and
// the hostile responses all run against this repository's own containers, and how OkHttp
// handles them on Java 8 is a question worth an answer.
val mockServerSuites = suites("BasicMockServerTest", "BasicProxyTest", "SocksProxyTest")

// `-PtestJavaVersion`, as the root build reads it. BasicLoomTest is already excluded from
// `test` and disables itself below 21 besides, so it needs nothing here.
val testJavaVersion =
  providers
    .gradleProperty("testJavaVersion")
    .map(String::toInt)
    .getOrElse(21)

val mockServerRuns = testJavaVersion >= 17

tasks.test {
  val tlsPolicy = layout.buildDirectory.file("test-results/tlspolicy-test.json")
  systemProperty("testbed.tlspolicy.report", tlsPolicy.get().asFile.absolutePath)
  outputs.file(tlsPolicy)

  (loomSuites + hostileSuites + postQuantumSuites).forEach(filter::excludeTestsMatching)
  if (!mockServerRuns) {
    mockServerSuites.forEach(filter::excludeTestsMatching)
    doFirst {
      logger.lifecycle("Skipping the MockServer suites: its client is Java 17 bytecode, and this run is on $testJavaVersion")
    }
  }
}

val loomTest = tasks.register<Test>("loomTest") {
  group = "verification"
  description = "Reports carrier-thread pinning in OkHttp. Records failures without failing the build."

  val testSourceSet = sourceSets.test.get()
  testClassesDirs = testSourceSet.output.classesDirs
  classpath = testSourceSet.runtimeClasspath
  loomSuites.forEach(filter::includeTestsMatching)

  // Virtual threads are the whole subject, and BasicLoomTest disables itself below 21. There the
  // task could only produce an empty run.
  enabled = testJavaVersion >= 21

  ignoreFailures = true
}

val hostileTest =
  tasks.register<Test>("hostileTest") {
    group = "verification"
    description = "Reports whether OkHttp retries a request the server killed. Records failures without failing the build."

    val testSourceSet = sourceSets.test.get()
    testClassesDirs = testSourceSet.output.classesDirs
    classpath = testSourceSet.runtimeClasspath
    hostileSuites.forEach(filter::includeTestsMatching)

    ignoreFailures = true
  }

val postQuantumTest =
  tasks.register<Test>("postQuantumTest") {
    group = "verification"
    description = "Reports whether OkHttp can connect using X25519MLKEM768, and what pinning named groups costs. Records failures without failing the build."

    val testSourceSet = sourceSets.test.get()
    testClassesDirs = testSourceSet.output.classesDirs
    classpath = testSourceSet.runtimeClasspath
    postQuantumSuites.forEach(filter::includeTestsMatching)

    val namedGroups = layout.buildDirectory.file("test-results/namedgroups-postQuantumTest.json")
    systemProperty("testbed.namedgroups.report", namedGroups.get().asFile.absolutePath)
    outputs.file(namedGroups)

    ignoreFailures = true
  }

tasks.check {
  dependsOn(loomTest, hostileTest, postQuantumTest)
}

dependencies {
  testImplementation("com.squareup.okhttp3:okhttp:$okhttpVersion")

  // A real trust manager from the fixture CA, without a KeyStore dance and without weakening
  // verification. okhttp-tls is published, so this stays inside the public-API-only rule.
  testImplementation("com.squareup.okhttp3:okhttp-tls:$okhttpVersion")

  // SvcParamTest points a DoH client at the ECH fixture's resolver, which is the only way to ask
  // about `HTTPS` record parameters nobody publishes.
  testImplementation("com.squareup.okhttp3:okhttp-dnsoverhttps:$okhttpVersion")

  // NamedGroupsTest's post-quantum provider: Conscrypt sets named groups on every JDK and offers
  // X25519MLKEM768, where JSSE needs Java 20 for the first and a JDK with hybrid key exchange for the second.
  testImplementation(libs.conscrypt.openjdk.uber)

  testImplementation(libs.testballoon.core)
  // The exception TestBalloon reports as a skipped test rather than a failed one.
  testImplementation(libs.opentest4j)
  testImplementation(libs.assertk)
  testImplementation(libs.testcontainers)
  testImplementation(libs.mockserver)
  testImplementation(libs.mockserver.client)
}
