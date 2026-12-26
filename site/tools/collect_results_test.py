import importlib.util
import json
import pathlib
import tempfile
import unittest


MODULE_PATH = pathlib.Path(__file__).with_name("collect_results.py")
SPEC = importlib.util.spec_from_file_location("collect_results", MODULE_PATH)
assert SPEC and SPEC.loader
collect_results = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(collect_results)


class CollectResultsTest(unittest.TestCase):
    def test_named_groups_are_kept_per_platform(self):
        report = {
            "task": "postQuantumTest",
            "javaVersion": "21.0.9",
            "observations": [
                {"provider": "JSSE", "configuration": "default", "listener": "any group",
                 "outcome": "connected", "offered": ["X25519", "CurveP256"], "negotiated": "X25519",
                 "helloRetryRequest": False, "detail": ""},
            ],
        }
        artifacts = []
        with tempfile.TemporaryDirectory() as temporary_dir:
            for java in ("21", "25"):
                artifact = pathlib.Path(temporary_dir) / f"container-test-results-pinned-jdk{java}"
                (artifact / "postQuantumTest").mkdir(parents=True)
                (artifact / "run-metadata.json").write_text(json.dumps({
                    "workflow": "containers", "okhttpVersion": "5.4.0", "platform": f"JDK {java}",
                }))
                (artifact / "postQuantumTest" / "TEST-x.xml").write_text(
                    '<testsuite name="okhttp.testbed.containers.NamedGroupsMatrixTest">'
                    '<testcase name="probe"/></testsuite>'
                )
                (artifact / "namedgroups-postQuantumTest.json").write_text(json.dumps(report))
                artifacts.append(collect_results.parse_artifact(artifact))

        [version] = collect_results.group_by_version(artifacts)
        self.assertEqual(["JDK 21", "JDK 25"], [r["platform"] for r in version["namedGroups"]])
        self.assertEqual(["X25519", "CurveP256"], version["namedGroups"][0]["observations"][0]["offered"])

    def test_metadata_only_artifact_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary_dir:
            artifact = pathlib.Path(temporary_dir)
            (artifact / "run-metadata.json").write_text(
                json.dumps({"workflow": "android-ech", "okhttpVersion": "snapshot"})
            )

            self.assertIsNone(collect_results.parse_artifact(artifact))

    def test_testballoon_suite_is_named_after_its_file(self):
        with tempfile.TemporaryDirectory() as temporary_dir:
            xml = pathlib.Path(temporary_dir) / "TEST-suite_x.xml"
            xml.write_text(
                """<testsuite name="suite_okhttp.testbed.containers.BadChainTest">
                <testcase name="goodChainIsAccepted" classname="suite_okhttp.testbed.containers.BadChainTest"/>
                </testsuite>"""
            )

            suite = collect_results.parse_suite(xml, "test", "containers", "", "JDK 21")

        self.assertEqual("BadChainTest", suite["name"])
        self.assertEqual("okhttp.testbed.containers.BadChainTest", suite["className"])
        self.assertEqual("okhttp.testbed.containers.BadChainTest", suite["cases"][0]["className"])

    def test_tracked_android_37_1_ct_skip_is_expected(self):
        with tempfile.TemporaryDirectory() as temporary_dir:
            xml = pathlib.Path(temporary_dir) / "TEST-ct.xml"
            xml.write_text(
                """<testsuite name="okhttp.testbed.android.ech.CertificateTransparencyTest">
                <testcase name="unloggedCertificateIsRejectedWhenCtIsEnforced[emulator-5554 - 37]">
                  <failure>org.junit.AssumptionViolatedException: Known API 37.1 x86_64 emulator CT issue</failure>
                </testcase>
                </testsuite>"""
            )

            suite = collect_results.parse_suite(
                xml,
                "connectedAndroidTest",
                "android-ech",
                "https://example.test/run",
                "Android emulator API 37.1 · x86_64",
                "API 37.1",
            )

            self.assertEqual(1, suite["expected"])
            self.assertEqual(0, suite["skipped"])
            self.assertIn("issues/93", suite["cases"][0]["expectedReason"])

    def test_android_assumption_failure_is_normalized_to_skip(self):
        with tempfile.TemporaryDirectory() as temporary_dir:
            xml = pathlib.Path(temporary_dir) / "TEST-public.xml"
            xml.write_text(
                """<testsuite name="okhttp.testbed.android.ech.PublicEncryptedClientHelloTest">
                <testcase name="cloudflareUsesEch[emulator-5554 - 37]">
                  <failure>org.junit.AssumptionViolatedException: no outbound route</failure>
                </testcase>
                </testsuite>"""
            )

            suite = collect_results.parse_suite(
                xml,
                "connectedAndroidTest",
                "android-ech",
                "https://example.test/run",
                "Android emulator API 37.1 · x86_64",
                "API 37.1",
            )

            self.assertEqual(0, suite["failed"])
            self.assertEqual(1, suite["skipped"])

    def test_other_ct_variants_are_not_suppressed(self):
        self.assertEqual(
            "",
            collect_results.expected_reason(
                "CertificateTransparencyTest",
                "unloggedCertificateIsRejectedWhenCtIsEnforced",
                "Android emulator API 36 · x86_64",
                "API 36",
            ),
        )

    def test_android_fixture_ech_failure_is_critical_but_reporting(self):
        with tempfile.TemporaryDirectory() as temporary_dir:
            xml = pathlib.Path(temporary_dir) / "TEST-ech.xml"
            xml.write_text(
                """<testsuite name="okhttp.testbed.android.ech.EncryptedClientHelloTest">
                <testcase name="greenPathAcceptsEncryptedClientHello[emulator-5554 - 37]">
                  <failure message="expected echAccepted true but was false" />
                </testcase>
                </testsuite>"""
            )

            suite = collect_results.parse_suite(
                xml,
                "connectedAndroidTest",
                "android-ech",
                "https://example.test/run",
                "Android emulator API 37.1 · x86_64",
                "API 37.1",
            )

            self.assertTrue(suite["reporting"])
            self.assertEqual("critical", suite["severity"])
            self.assertEqual("failed", collect_results.suite_status(suite))


if __name__ == "__main__":
    unittest.main()
