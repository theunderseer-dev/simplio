package com.theunderseer.simplio.notifications

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class MacNativeLibrarySmokeTest {
    @Test
    fun loadsCompiledMacOsNotificationsLibraryWhenRunningOnMacOs() {
        val osName = System.getProperty("os.name").orEmpty()
        if (!osName.startsWith("Mac")) return
        val path = System.getProperty("simplio.macNotificationsLibrary")
        assertTrue(!path.isNullOrBlank(), "Missing simplio.macNotificationsLibrary system property")
        val library = File(path)
        assertTrue(library.isFile && library.length() > 0L, "Expected compiled dylib at $path")
        System.load(library.absolutePath)
    }
}
