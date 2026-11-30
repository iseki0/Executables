package space.iseki.executables.sbom

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Format and quoting expectations follow Go's runtime/debug.ParseBuildInfo and
// strconv.Unquote: https://go.dev/src/runtime/debug/mod.go and /src/strconv/quote.go.
class GoBuildInfoTest {
    @Test
    fun testEmptyAndUnknownRecordsDoNotInventBuildInfo() {
        assertEquals(GoBuildInfo(), GoBuildInfo.parse(""))
        assertEquals(GoBuildInfo(), GoBuildInfo.parse("\nfuture\tignored\npath without a tab\n"))

        // ParseBuildInfo deliberately leaves the separately stored Go version unset.
        val info = GoBuildInfo.parse("go\tgo1.27.0\npath\texample.com/app/cmd/tool\n")
        assertEquals("", info.goVersion)
        assertEquals("example.com/app/cmd/tool", info.path)
        assertNull(info.main)
    }

    @Test
    fun testParsesModulesInOrderWithOptionalAndEmptyChecksums() {
        val info = GoBuildInfo.parse(
            "path\texample.com/app/cmd/tool\n" +
                "mod\texample.com/app\t(devel)\n" +
                "dep\texample.com/first\tv1.2.3\th1:first\n" +
                "dep\texample.com/second\tv2.0.0\n" +
                "dep\texample.com/third\tv3.0.0\t\n"
        )

        assertEquals("example.com/app/cmd/tool", info.path)
        assertEquals(GoModule("example.com/app", "(devel)"), info.main)
        assertEquals(
            listOf(
                GoModule("example.com/first", "v1.2.3", "h1:first"),
                GoModule("example.com/second", "v2.0.0"),
                GoModule("example.com/third", "v3.0.0", ""),
            ),
            info.deps,
        )
    }

    @Test
    fun testRetainsMainModuleReplacement() {
        val info = GoBuildInfo.parse(
            "mod\texample.com/app\tv1.0.0\n" +
                "=>\texample.com/fork\tv1.0.1\th1:fork\n" +
                "dep\texample.com/library\tv2.0.0\th1:library\n"
        )

        assertEquals(
            GoModule(
                "example.com/app", "v1.0.0",
                replace = GoModule("example.com/fork", "v1.0.1", "h1:fork"),
            ),
            info.main,
        )
        assertEquals(listOf(GoModule("example.com/library", "v2.0.0", "h1:library")), info.deps)
    }

    @Test
    fun testReplacementOnlyChangesTheLastDependency() {
        val info = GoBuildInfo.parse(
            "mod\texample.com/app\t(devel)\n" +
                "dep\texample.com/library\tv1.0.0\n" +
                "dep\texample.com/library\tv1.0.0\n" +
                "=>\texample.com/fork\tv1.1.0\th1:fork\n" +
                "dep\texample.com/other\tv2.0.0\th1:other\n"
        )

        assertEquals(GoModule("example.com/app", "(devel)"), info.main)
        assertEquals(
            listOf(
                GoModule("example.com/library", "v1.0.0"),
                GoModule(
                    "example.com/library", "v1.0.0",
                    replace = GoModule("example.com/fork", "v1.1.0", "h1:fork"),
                ),
                GoModule("example.com/other", "v2.0.0", "h1:other"),
            ),
            info.deps,
        )
    }

    @Test
    fun testLocalReplacementRetainsEmptyVersionAndChecksum() {
        val info = GoBuildInfo.parse("mod\texample.com/app\t(devel)\n=>\t../local-app\t\t\n")

        assertEquals(GoModule("../local-app", "", ""), assertNotNull(info.main).replace)
    }

    @Test
    fun testConsecutiveReplacementsAreRejected() {
        assertInvalid(
            "mod\texample.com/app\t(devel)\n=>\t../first\t\t\n=>\t../second\t\t\n",
            3,
            "replacement with no module on previous line",
        )
    }

    @Test
    fun testUnquotedSettingsPreserveEmptyValuesEqualsAndBackslashes() {
        val info = GoBuildInfo.parse(
            "build\t-compiler=gc\n" +
                "build\tCGO_CFLAGS=\n" +
                "build\tDefaultGODEBUG=a=b,c=d\n" +
                "build\tPATH=C:\\tools\\go\n" +
                "build\t\"\"=\n"
        )

        assertEquals(
            listOf(
                GoBuildSetting("-compiler", "gc"),
                GoBuildSetting("CGO_CFLAGS", ""),
                GoBuildSetting("DefaultGODEBUG", "a=b,c=d"),
                GoBuildSetting("PATH", "C:\\tools\\go"),
                GoBuildSetting("", ""),
            ),
            info.settings,
        )
    }

    @Test
    fun testQuotedKeysFindTheEqualsAfterTheClosingQuote() {
        val info = GoBuildInfo.parse(
            "build\t\"key=part\"=\"hello world\"\n" +
                "build\t\"key\\\"=part\"=value=part\n" +
                "build\t\"line\\nkey\"=\"line\\nvalue\"\n" +
                "build\t-ldflags=\"-X 'example.com/app.Version=a=b'\"\n"
        )

        assertEquals(
            listOf(
                GoBuildSetting("key=part", "hello world"),
                GoBuildSetting("key\"=part", "value=part"),
                GoBuildSetting("line\nkey", "line\nvalue"),
                GoBuildSetting("-ldflags", "-X 'example.com/app.Version=a=b'"),
            ),
            info.settings,
        )
    }

    @Test
    fun testRawStringsKeepBackslashesAndDiscardCarriageReturns() {
        val info = GoBuildInfo.parse("build\t`raw=key`=`C:\\temp\\name\r`\n")

        assertEquals(listOf(GoBuildSetting("raw=key", "C:\\temp\\name")), info.settings)
    }

    @Test
    fun testInterpretedStringsDecodeGoControlEscapes() {
        val info = GoBuildInfo.parse("build\tVALUE=\"\\a\\b\\f\\n\\r\\t\\v\\\\\\\"\"\n")

        assertEquals(listOf(GoBuildSetting("VALUE", "\u0007\b\u000c\n\r\t\u000b\\\"")), info.settings)
    }

    @Test
    fun testUnicodeAndByteEscapesDecodeToTheSameText() {
        val info = GoBuildInfo.parse(
            "build\tVALUE=\"\\xE6\\x97\\xA5\\346\\234\\254\\u8a9e\\U0001F600\\000\"\n"
        )

        assertEquals(listOf(GoBuildSetting("VALUE", "日本語\uD83D\uDE00\u0000")), info.settings)
    }

    @Test
    fun testInvalidRecordDiagnosticsCountBlankAndUnknownLines() {
        val invalidRecords = listOf(
            "mod\texample.com/app" to "expected 2 or 3 columns; got 1",
            "dep\texample.com/app\tv1\th1:sum\textra" to "expected 2 or 3 columns; got 4",
            "=>\texample.com/app\tv1" to "expected 3 columns for replacement; got 2",
            "=>\texample.com/app\tv1\th1:sum" to "replacement with no module on previous line",
        )
        for ((record, reason) in invalidRecords) {
            assertInvalid("\nfuture\tignored\npath\texample.com/app\n$record\n", 4, reason)
        }
    }

    @Test
    fun testInvalidSettingsAreRejectedInsteadOfPartiallyParsed() {
        val invalidSettings = listOf(
            "" to "build line missing '='",
            "=value" to "build line with missing key",
            "key" to "build line missing '=' after key",
            "\"key\"" to "build line missing '=' after quoted key",
            "\"key\"x=value" to "unexpected character after quoted key",
            "\"key=value" to "invalid quoted key in build line",
            "\"key\\q\"=value" to "invalid quoted key in build line",
            "bad key=value" to "unquoted key must be quoted",
            "key=bad value" to "unquoted value must be quoted",
            "key=\"value\"junk" to "invalid quoted value in build line",
            "key=`value`junk" to "invalid quoted value in build line",
            "key=`value" to "invalid quoted value in build line",
            "key=\"value" to "invalid quoted value in build line",
        )
        for ((setting, reason) in invalidSettings) {
            assertInvalid("path\texample.com/app\nbuild\t$setting\n", 2, reason)
        }
    }

    @Test
    fun testMalformedGoEscapesAreRejected() {
        val invalidEscapes = listOf(
            "\\q", "\\'", "\\x0", "\\xgg", "\\12", "\\400",
            "\\uD800", "\\uDFFF", "\\U00110000", "\\Uffffffff",
        )
        for (escape in invalidEscapes) {
            assertInvalid("build\tVALUE=\"$escape\"\n", 1, "invalid quoted value in build line")
        }
    }

    @Test
    fun testFinalLineWithoutNewlineRemainsSupported() {
        // The Kotlin API already accepts this, unlike Go's LF-terminated parser.
        assertEquals(
            listOf(GoBuildSetting("GOOS", "linux")),
            GoBuildInfo.parse("build\tGOOS=linux").settings,
        )
    }

    @Test
    fun testModulePurlsPreserveNamespaceAndEncodeDevelopmentVersion() {
        val info = GoBuildInfo.parse(
            "mod\texample.com/team/app\t(devel)\n" +
                "dep\texample.com/team/library\tv1.2.3\th1:library\n"
        )

        assertEquals("pkg:golang/example.com/team/app@%28devel%29", assertNotNull(info.main).purl)
        assertEquals("pkg:golang/example.com/team/library@v1.2.3", info.deps.single().purl)
    }

    private fun assertInvalid(data: String, line: Int, reason: String) {
        val error = assertFailsWith<IllegalArgumentException> { GoBuildInfo.parse(data) }
        assertTrue(error.message.orEmpty().startsWith("could not parse Go build info: line $line: "))
        assertContains(error.message.orEmpty(), reason)
        assertNotNull(error.cause)
    }
}
