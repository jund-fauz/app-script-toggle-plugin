package com.jundfauz.appscriptenvironment.versions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppsScriptManifestTest {

    private fun manifest(entry: String) = """
        {
          "timeZone": "Asia/Jakarta",
          "dependencies": {
            "enabledAdvancedServices": [{ "userSymbol": "Sheets", "version": "v4", "serviceId": "sheets" }],
            "libraries": [
              $entry
            ]
          }
        }
    """.trimIndent()

    private fun entry(version: String, developmentMode: String, id: String = "1Abc-_9") =
        """{ "userSymbol": "MASTER", "libraryId": "$id", "version": "$version", "developmentMode": $developmentMode }"""

    @Test
    fun readsVersionAndHead() {
        fun version(version: String, dev: String) =
            AppsScriptManifest.parseLibraries(manifest(entry(version, dev))).single()
        assertEquals(ManifestLibrary("MASTER", "1Abc-_9", 57), version("57", "false"))
        assertNull(version("38", "true").version)
        assertNull(version("0", "false").version)
    }

    @Test
    fun ignoresBrokenManifestsAndUnsafeIds() {
        for (text in listOf("", "{", "[]", "{}", manifest("1"), manifest(entry("5", "false", "../../x")), manifest(entry("5", "false", "--help")))) {
            assertEquals(text, emptyList<ManifestLibrary>(), AppsScriptManifest.parseLibraries(text))
        }
    }

    @Test
    fun changesOnlyTheVersion() {
        val text = manifest(entry("57", "false"))
        assertEquals(manifest(entry("60", "false")), AppsScriptManifest.withVersion(text, "MASTER", 60))
        assertEquals(manifest(entry("0", "true")), AppsScriptManifest.withVersion(text, "MASTER", null))
        assertEquals(text, AppsScriptManifest.withVersion(manifest(entry("0", "true")), "MASTER", 57))
        assertNull(AppsScriptManifest.withVersion(text, "OTHER", 60))
    }

    @Test
    fun addsMissingDevelopmentMode() {
        val text = manifest("""{ "userSymbol": "MASTER", "libraryId": "1Abc", "version": "57" }""")
        val changed = AppsScriptManifest.withVersion(text, "MASTER", null)!!
        assertEquals(ManifestLibrary("MASTER", "1Abc", null), AppsScriptManifest.parseLibraries(changed).single())
    }

    @Test
    fun parsesVersionsNewestFirst() {
        val json = """[{"versionNumber": 55}, {"versionNumber": 60, "description": "v1.5.0"}]"""
        assertEquals(listOf(LibraryVersion(60, "v1.5.0"), LibraryVersion(55, "")), ClaspCli.parseVersions(json))
    }

    @Test
    fun recognizesFailures() {
        assertEquals(ClaspProblem.NOT_LOGGED_IN, ClaspCli.failure("No credentials found.\n").problem)
        assertEquals(ClaspProblem.OUTDATED, ClaspCli.failure("error: unknown option '--json'").problem)
        val failure = ClaspCli.failure("Requested entity was not found.\n")
        assertEquals(ClaspProblem.FAILED, failure.problem)
        assertEquals("Requested entity was not found.", failure.message)
    }
}
