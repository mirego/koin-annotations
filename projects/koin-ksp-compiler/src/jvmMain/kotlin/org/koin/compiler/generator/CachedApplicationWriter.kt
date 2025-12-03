/*
 * Copyright 2017-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.koin.compiler.generator

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.KSPLogger
import org.koin.compiler.cache.CachedApplication
import org.koin.compiler.cache.CachedModuleInclude
import org.koin.compiler.cache.DefinitionCache
import org.koin.compiler.generator.ext.appendText
import org.koin.compiler.generator.ext.getNewFile
import org.koin.compiler.generator.ext.toSourceString
import java.io.OutputStream

class CachedApplicationWriter(
    private val codeGenerator: CodeGenerator,
    private val application: CachedApplication,
    private val definitionCache: DefinitionCache,
    private val logger: KSPLogger,
    private val isViewModelMPActive: Boolean
) {
    private var fileStream: OutputStream? = null

    private val fileName: String = generateApplicationFileName()
    private val extensionBase = application.packageName + "." + application.name
    private val visibility = application.visibility.toSourceString()

    private fun write(s: String) { fileStream?.appendText(s) }
    private fun writeln(s: String) = write("$s\n")
    private fun writeEmptyLine() = writeln("")

    private fun generateApplicationFileName(): String {
        val extensionName = application.packageName.replace(".", "$")
        return "${application.name}Gen${extensionName}"
    }

    fun writeApplication() {
        fileStream = codeGenerator.getNewFile(fileName = fileName)

        writeImports()
        writeConfigurationMap()
        writeKoinConfigurationField()
        writeStartKoinFunction()
        writeKoinApplicationFunction()

        fileStream?.apply {
            flush()
            close()
        }
    }

    private fun writeImports() {
        writeln(APP_HEADER)
        writeEmptyLine()
    }

    private fun writeConfigurationMap() {
        val configurationListString = application.configurations
            ?.flatMap { configuration -> configuration.modules }
            ?.distinct()
            ?.let { generateIncludes(it.sortedBy { inc -> inc.packageName + "." + inc.className }) }
        writeln("$visibility val $extensionBase.configurationModules : List<Module> get() = listOf($configurationListString)")
    }

    private fun writeKoinConfigurationField() {
        val moduleIncludes = application.moduleIncludes?.let {
            "+ listOf(${generateIncludes(it.sortedBy { inc -> inc.packageName + "." + inc.className })})"
        } ?: ""
        val configString = """
            $visibility fun $extensionBase.koinConfiguration(config : KoinAppDeclaration?=null) : KoinAppDeclaration = {
                includes(config)
                modules(configurationModules$moduleIncludes)
            }
        """.trimIndent()

        writeln(configString)
    }

    private fun writeStartKoinFunction() {
        writeln("""
            @KoinApplicationDslMarker
            $visibility fun $extensionBase.startKoin(config : KoinAppDeclaration?=null) : KoinApplication {
                return KoinPlatformTools.defaultContext().startKoin(koinConfiguration(config))
            }
        """.trimIndent())
    }

    private fun writeKoinApplicationFunction() {
        writeln("""
            @KoinApplicationDslMarker
            $visibility fun $extensionBase.koinApplication(config : KoinAppDeclaration?=null) : KoinApplication {
                return org.koin.dsl.koinApplication(koinConfiguration(config))
            }
        """.trimIndent())
    }

    private fun generateIncludes(modules: List<CachedModuleInclude>): String {
        return modules.joinToString(separator = ",\n\t\t") {
            val ctor = if (!it.isObject) "()" else ""
            if (it.packageName.isEmpty()) "${it.className}$ctor.module"
            else "${it.packageName}.${it.className}$ctor.module"
        }
    }
}
