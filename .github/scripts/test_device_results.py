import tempfile
import unittest
from pathlib import Path

import device_results

SOURCE = """package app

import org.junit.Test

private class Fake

@RunWith(AndroidJUnit4::class)
class ExportTest {
    @Test
    fun first() = runBlocking {
    }

    @org.junit.Test(timeout = 5_000)
    fun second() {
    }

    private fun helper() = Unit
}
"""


class DeviceResultsTest(unittest.TestCase):
    def check(self, cases, *options):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "ExportTest.kt").write_text(SOURCE, encoding="utf-8")
            (root / "device").mkdir()
            (root / "device" / "TEST-pixel.xml").write_text(
                f"<testsuite>{cases}</testsuite>", encoding="utf-8"
            )
            device_results.main([str(root), str(root / "ExportTest.kt"), *options])

    def case(self, name, content=""):
        return f'<testcase classname="app.ExportTest" name="{name}">{content}</testcase>'

    def test_accepts_every_declared_test(self):
        self.check(self.case("first") + self.case("second"))

    def test_rejects_a_missing_test(self):
        with self.assertRaisesRegex(SystemExit, "1 of 2 .*ExportTest.second"):
            self.check(self.case("first"))

    def test_rejects_repeated_results_of_one_test(self):
        with self.assertRaisesRegex(SystemExit, "ExportTest.second"):
            self.check(self.case("first") * 2)

    def test_rejects_skipped_and_failed_tests(self):
        for outcome in ("<skipped/>", "<failure/>", "<error/>"):
            with self.subTest(outcome), self.assertRaisesRegex(SystemExit, "ExportTest.second"):
                self.check(self.case("first") + self.case("second", outcome))

    def test_rejects_sources_without_tests(self):
        with self.assertRaisesRegex(SystemExit, "No tests found"):
            self.check(self.case("first"), "--except", "ExportTest")


if __name__ == "__main__":
    unittest.main()
