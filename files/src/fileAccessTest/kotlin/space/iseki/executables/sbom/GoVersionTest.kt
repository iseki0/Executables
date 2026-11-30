package space.iseki.executables.sbom

import space.iseki.executables.common.FileFormat
import space.iseki.executables.common.open
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class GoVersionTest {
    val base = "src/fileAccessTest/resources/go-version-tc"
    val files = listOf(
        "hello_1.13_darwin_amd64" to "go1.13.15",
        "hello_1.13_linux_amd64" to "go1.13.15",
        "hello_1.13_linux_arm64" to "go1.13.15",
        "hello_1.13_windows_amd64.exe" to "go1.13.15",
        "hello_1.14_darwin_amd64" to "go1.14.15",
        "hello_1.14_linux_amd64" to "go1.14.15",
        "hello_1.14_linux_arm64" to "go1.14.15",
        "hello_1.14_windows_amd64.exe" to "go1.14.15",
        "hello_1.15_darwin_amd64" to "go1.15.15",
        "hello_1.15_linux_amd64" to "go1.15.15",
        "hello_1.15_linux_arm64" to "go1.15.15",
        "hello_1.15_windows_amd64.exe" to "go1.15.15",
        "hello_1.16_darwin_amd64" to "go1.16.15",
        "hello_1.16_darwin_arm64" to "go1.16.15",
        "hello_1.16_linux_amd64" to "go1.16.15",
        "hello_1.16_linux_arm64" to "go1.16.15",
        "hello_1.16_windows_amd64.exe" to "go1.16.15",
        "hello_1.17_darwin_amd64" to "go1.17.13",
        "hello_1.17_darwin_arm64" to "go1.17.13",
        "hello_1.17_linux_amd64" to "go1.17.13",
        "hello_1.17_linux_arm64" to "go1.17.13",
        "hello_1.17_windows_amd64.exe" to "go1.17.13",
        "hello_1.17_windows_arm64.exe" to "go1.17.13",
        "hello_1.18_darwin_amd64" to "go1.18.10",
        "hello_1.18_darwin_arm64" to "go1.18.10",
        "hello_1.18_linux_amd64" to "go1.18.10",
        "hello_1.18_linux_arm64" to "go1.18.10",
        "hello_1.18_windows_amd64.exe" to "go1.18.10",
        "hello_1.18_windows_arm64.exe" to "go1.18.10",
        "hello_1.19_darwin_amd64" to "go1.19.13",
        "hello_1.19_darwin_arm64" to "go1.19.13",
        "hello_1.19_linux_amd64" to "go1.19.13",
        "hello_1.19_linux_arm64" to "go1.19.13",
        "hello_1.19_windows_amd64.exe" to "go1.19.13",
        "hello_1.19_windows_arm64.exe" to "go1.19.13",
        "hello_1.20_darwin_amd64" to "go1.20.14",
        "hello_1.20_darwin_arm64" to "go1.20.14",
        "hello_1.20_linux_amd64" to "go1.20.14",
        "hello_1.20_linux_arm64" to "go1.20.14",
        "hello_1.20_windows_amd64.exe" to "go1.20.14",
        "hello_1.20_windows_arm64.exe" to "go1.20.14",
        "hello_1.21_darwin_amd64" to "go1.21.13",
        "hello_1.21_darwin_arm64" to "go1.21.13",
        "hello_1.21_linux_amd64" to "go1.21.13",
        "hello_1.21_linux_arm64" to "go1.21.13",
        "hello_1.21_windows_amd64.exe" to "go1.21.13",
        "hello_1.21_windows_arm64.exe" to "go1.21.13",
        "hello_1.22_darwin_amd64" to "go1.22.12",
        "hello_1.22_darwin_arm64" to "go1.22.12",
        "hello_1.22_linux_amd64" to "go1.22.12",
        "hello_1.22_linux_arm64" to "go1.22.12",
        "hello_1.22_windows_amd64.exe" to "go1.22.12",
        "hello_1.22_windows_arm64.exe" to "go1.22.12",
        "hello_1.23_darwin_amd64" to "go1.23.12",
        "hello_1.23_darwin_arm64" to "go1.23.12",
        "hello_1.23_linux_amd64" to "go1.23.12",
        "hello_1.23_linux_arm64" to "go1.23.12",
        "hello_1.23_windows_amd64.exe" to "go1.23.12",
        "hello_1.23_windows_arm64.exe" to "go1.23.12",
        "hello_1.24_darwin_amd64" to "go1.24.9",
        "hello_1.24_darwin_arm64" to "go1.24.9",
        "hello_1.24_linux_amd64" to "go1.24.9",
        "hello_1.24_linux_arm64" to "go1.24.9",
        "hello_1.24_windows_amd64.exe" to "go1.24.9",
        "hello_1.24_windows_arm64.exe" to "go1.24.9",
        "hello_1.25_darwin_amd64" to "go1.25.14",
        "hello_1.25_darwin_arm64" to "go1.25.14",
        "hello_1.25_linux_amd64" to "go1.25.14",
        "hello_1.25_linux_arm64" to "go1.25.14",
        "hello_1.25_windows_amd64.exe" to "go1.25.14",
        "hello_1.25_windows_arm64.exe" to "go1.25.14",
        "hello_1.26_darwin_amd64" to "go1.26.11",
        "hello_1.26_darwin_arm64" to "go1.26.11",
        "hello_1.26_linux_amd64" to "go1.26.11",
        "hello_1.26_linux_arm64" to "go1.26.11",
        "hello_1.26_windows_amd64.exe" to "go1.26.11",
        "hello_1.26_windows_arm64.exe" to "go1.26.11",
        "hello_1.27_darwin_amd64" to "go1.27.4",
        "hello_1.27_darwin_arm64" to "go1.27.4",
        "hello_1.27_linux_amd64" to "go1.27.4",
        "hello_1.27_linux_arm64" to "go1.27.4",
        "hello_1.27_windows_amd64.exe" to "go1.27.4",
        "hello_1.27_windows_arm64.exe" to "go1.27.4",
    )

    @Test
    fun testAllVersions() {
        for ((file, version) in files) {
            val path = "$base/$file"
            val sbom = try {
                assertNotNull(FileFormat.open(path), file).use { GoSBom.readFrom(it) }
            } catch (e: SBomReadingException) {
                fail("Could not read Go build information from $file: ${e.message}", e)
            }
            assertEquals(version, sbom.version, file)

            val (_, release, os, arch) = file.removeSuffix(".exe").split('_')
            val minor = release.substringAfter('.').toInt()
            if (minor <= 15) {
                assertNull(sbom.buildInfo, "$file: predates module-enabled fixtures")
                continue
            }

            val info = assertNotNull(sbom.buildInfo, file)
            assertEquals(version, info.goVersion, file)
            assertTrue(info.deps.isEmpty(), "$file: no external dependencies")
            val packagePath = if (minor >= 25) {
                "example.com/executables/go-version-fixture"
            } else {
                "command-line-arguments"
            }
            assertEquals(packagePath, info.path, file)
            if (minor <= 17 || minor >= 25) {
                val main = assertNotNull(info.main, file)
                assertEquals(packagePath, main.path, file)
                assertEquals("(devel)", main.version, file)
                assertEquals("", main.sum, file)
                assertNull(main.replace, file)
            } else {
                assertNull(info.main, file)
            }

            if (minor <= 17) {
                assertTrue(info.settings.isEmpty(), file)
                continue
            }
            val settings = info.settings.associate { it.key to it.value }
            assertEquals(info.settings.size, settings.size, "$file: duplicate setting keys")
            assertEquals(os, settings["GOOS"], file)
            assertEquals(arch, settings["GOARCH"], file)
            assertEquals("gc", settings["-compiler"], file)
            val cgo = if (minor <= 24 && os == "linux" && arch == "arm64") "1" else "0"
            assertEquals(cgo, settings["CGO_ENABLED"], file)
            if (minor >= 19) assertEquals("true", settings["-trimpath"], file)
            if (minor >= 20) assertEquals("exe", settings["-buildmode"], file)
            if (arch == "amd64") assertEquals("v1", settings["GOAMD64"], file)
            if (minor >= 23 && arch == "arm64") assertEquals("v8.0", settings["GOARM64"], file)
        }
    }
}
