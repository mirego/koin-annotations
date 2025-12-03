package org.koin.compiler.generator.ext

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.symbol.KSFile
import org.koin.compiler.generator.GenerationConfig
import java.io.OutputStream

fun CodeGenerator.getNewFile(
    packageName: String = GenerationConfig.getGenerationPath(),
    fileName: String,
    sourceFiles: List<KSFile> = emptyList(),
    aggregating: Boolean = true
): OutputStream {
    return try {
        val dependencies = if (sourceFiles.isNotEmpty()) {
            Dependencies(aggregating, *sourceFiles.toTypedArray())
        } else {
            Dependencies.ALL_FILES
        }
        createNewFile(
            dependencies,
            packageName,
            fileName
        )
    } catch (ex: FileAlreadyExistsException){
        ex.file.outputStream()
    }
}