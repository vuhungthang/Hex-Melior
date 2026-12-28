package ly.anoma.hex.language

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review point 4: the generated Polish pack licence file carries the repository's complete MIT notice for
 * Hex-derived parts, separates pack/upstream/third-party work and invents no licence version. */
class PackBuilderTest {
    private fun repoFile(relative: String): File {
        val roots = listOf(".", "..", "../..", "../../..", "android", "../android")
            .map(::File).filter { it.isDirectory }
        roots.firstOrNull { File(it, relative).isFile }?.let { return File(it, relative) }
        return File(relative)
    }

    private fun generatedLicences(): String {
        val script = repoFile("android/scripts/build-language-pack-pl.py")
        assertTrue("pack builder not found", script.isFile)
        val code = "import runpy,sys; d=runpy.run_path(sys.argv[1]); sys.stdout.write(d['licenses_text'](55155))"
        val process = ProcessBuilder("python3", "-c", code, script.absolutePath)
            .redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        assertEquals("pack builder licences failed: $output", 0, process.waitFor())
        return output
    }

    @Test fun generatedLicencesIncludeMitNoticeSeparateOriginsAndKeepAllExistingNotices() {
        val repoLicense = repoFile("LICENSE").readText(Charsets.UTF_8).trim()
        val text = generatedLicences()
        assertTrue("complete repository MIT notice must appear verbatim", text.contains(repoLicense))
        assertTrue(text.contains("Copyright (c) 2026 Christopher Langton"))
        assertTrue(text.contains("Permission is hereby granted, free of charge, to any person obtaining a copy"))
        val replacement = "This unofficial pack includes data derived from Hex. The original data sources and their licences are listed below."
        assertTrue("new separating sentence is missing", text.contains(replacement))
        assertFalse("old ownership sentence must be gone",
            text.contains("Manifest, layout and licence texts are Hex's own work."))
        for (heading in listOf("Pack-specific work", "Upstream work", "Third-party licence texts"))
            assertTrue("missing separated section $heading", text.contains(heading))
        for (kept in listOf(
            "Polish language pack pl-1",
            "National Corpus of Polish",
            "PoliMorf 2018-07-23",
            "2-clause BSD",
            "ParlaMint 5.0",
            "Creative Commons Attribution licence",
            "Creative Commons Attribution 4.0 International",
            "Helium314/aosp-dictionaries",
            "ff0cd52be8d9530200fefe8b296c53d4f662091e",
            "Attribution 4.0 International",
            "pl.hextm",
            "pl.valid",
            "pl.capitals",
            "layout.json",
            "postować",
        )) assertTrue("existing notice detail is missing: $kept", text.contains(kept))
        // The old CC BY 4.0 full text must still be present; the older sentence about licence texts being
        // Hex's own work must not be replaced with an invented licence version for NKJP.
        assertTrue(text.length > 20_000)
        assertTrue(text.contains("Attribution 4.0 International"))
    }
}
