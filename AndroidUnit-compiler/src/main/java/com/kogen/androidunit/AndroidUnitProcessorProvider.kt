package com.kogen.androidunit

import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider

/** Registered via `META-INF/services/com.google.devtools.ksp.processing.SymbolProcessorProvider` - this is what KSP actually discovers and calls. */
class AndroidUnitProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        AndroidUnitProcessor(environment)
}
