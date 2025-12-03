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
import com.google.devtools.ksp.symbol.Visibility
import org.koin.compiler.cache.*
import org.koin.compiler.generator.DefinitionWriter.Companion.CREATED_AT_START
import org.koin.compiler.generator.DefinitionWriter.Companion.TAB
import org.koin.compiler.generator.ext.appendText
import org.koin.compiler.generator.ext.getNewFile
import org.koin.compiler.generator.ext.toSourceString
import org.koin.compiler.metadata.*
import org.koin.compiler.metadata.tag.KoinTagWriter
import org.koin.compiler.scanner.ext.filterForbiddenKeywords
import org.koin.compiler.type.clearPackageSymbols
import com.google.devtools.ksp.processing.KSPLogger
import java.io.OutputStream

class CachedModuleWriter(
    private val codeGenerator: CodeGenerator,
    private val module: CachedModule,
    private val definitions: List<CachedDefinition>,
    private val logger: KSPLogger,
    private val isViewModelMPActive: Boolean,
    private val doExportDefinitions: Boolean = true,
    private val generateDefaultModule: Boolean = true
) {
    private var fileStream: OutputStream? = null
    private lateinit var definitionWriter: CachedDefinitionWriter

    private val modulePath = if (module.packageName.isEmpty()) module.name else "${module.packageName}.${module.name}"
    private val generatedField = "${module.packageName.replace(".", "_").clearPackageSymbols()}_${module.name}"
    private val fileName: String = generateModuleFileName()

    private val hasExternalDefinitions: Boolean = module.isDefault
    private val generateModuleBody: Boolean = if (module.isDefault) generateDefaultModule else true

    private fun write(s: String) { fileStream?.appendText(s) }
    private fun writeln(s: String) = write("$s\n")
    private fun writeEmptyLine() = writeln("")

    private fun generateModuleFileName(): String {
        return if (module.isDefault) {
            val hashContent = definitions.map { it.label }.sorted().joinToString()
            "KoinDefault-${KoinTagWriter.hashContent(hashContent)}"
        } else {
            val extensionName = module.packageName.split(".").joinToString("$") { it.lowercase() }
            "${module.name}Gen${extensionName}"
        }
    }

    fun writeModule() {
        fileStream = codeGenerator.getNewFile(fileName = fileName)
        definitionWriter = CachedDefinitionWriter(fileStream!!, logger)

        writeHeader()
        writeHeaderImports()

        if (hasExternalDefinitions) {
            if (!doExportDefinitions) {
                writeln("// Definitions export skipped")
                writeln("/*")
            }
            writeExternalDefinitionImports()
            writeExternalDefinitions()
            if (!doExportDefinitions) {
                writeln("*/")
            }
        }

        writeEmptyLine()

        if (module.isExpect && definitions.isEmpty()) {
            writeModuleFooter(closeBrackets = false)
        } else if (generateModuleBody) {
            writeModuleFunction()
            writeModuleInstance()
            writeModuleIncludes()
            if (!hasExternalDefinitions) {
                writeDefinitions()
            }
            writeExternalDefinitionCalls()
            writeModuleFooter()
        } else {
            writeModuleFooterWarning()
        }

        fileStream?.apply {
            flush()
            close()
        }
    }

    private fun writeHeader() {
        writeln(MODULE_HEADER)
    }

    private fun writeHeaderImports() {
        if (!module.isDefault && module.packageName.isEmpty() && !module.isSplit) {
            writeln("import ${module.name}")
        }
        writeln(generateImports())
    }

    private fun generateImports(): String {
        return definitions.flatMap { def -> listOf(def.keyword, def.keyword.parentKeyword) }
            .toSet()
            .mapNotNull { keyword ->
                if (!isViewModelMPActive && keyword == KOIN_VIEWMODEL) {
                    logger.warn("[Warning] KOIN_USE_COMPOSE_VIEWMODEL is deprecated and will be used by default. Please use 'KOIN_USE_COMPOSE_VIEWMODEL' = true, with '${KOIN_VIEWMODEL.import}'")
                    keyword?.import?.let { "import ${KOIN_VIEWMODEL_ANDROID.import}" }
                } else {
                    keyword?.import?.let { "import $it" }
                }
            }
            .joinToString(separator = "\n")
    }

    private fun writeExternalDefinitionImports() {
        writeln("""
            import org.koin.meta.annotations.ExternalDefinition
            import org.koin.core.definition.KoinDefinition
        """.trimIndent())
    }

    private fun writeExternalDefinitions() {
        definitions.forEach { def ->
            val prefix = generateDefinitionPrefix(def)
            definitionWriter.writeDefinition(def, isExternalDefinition = true, prefix = prefix)
        }
    }

    private fun writeModuleFunction() {
        writeln(generateModuleField())
    }

    private fun writeModuleInstance() {
        val needModuleInstance = definitions.any { it is CachedDefinition.FunctionDefinition && it.isClassFunction }
                && !module.type.isObject

        if (needModuleInstance) {
            writeln("${TAB}val $MODULE_INSTANCE = $modulePath()")
        }
    }

    private fun generateModuleField(): String {
        val visibilityString = module.visibility.toSourceString()
        val createdAtStartString = if (module.isCreatedAtStart != null && module.isCreatedAtStart) "($CREATED_AT_START)" else ""
        return "${visibilityString}val $generatedField : Module get() = module$createdAtStartString {"
    }

    private fun writeModuleIncludes() {
        if (module.includes?.isNotEmpty() == true) {
            writeln("${TAB}includes(${generateIncludes(module.includes.sortedBy { it.packageName + "." + it.className })})")
        }
    }

    private fun generateIncludes(modules: List<CachedModuleInclude>): String {
        return modules.joinToString(separator = ",\n\t\t") {
            val ctor = if (!it.isObject) "()" else ""
            if (it.packageName.isEmpty()) "${it.className}$ctor.module"
            else "${it.packageName}.${it.className}$ctor.module"
        }
    }

    private fun writeDefinitions() {
        val (standardDefinitions, scopeDefinitions) = definitions
            .sortedBy { it.packageName + "." + it.label }
            .partition { it.scope == null }

        standardDefinitions.forEach { def ->
            val prefix = generateDefinitionPrefix(def)
            definitionWriter.writeDefinition(def, isExternalDefinition = false, prefix = prefix)
        }

        scopeDefinitions
            .groupBy { it.scope }
            .forEach { (scope, scopeDefs) ->
                scope?.let { writeScope(scope, scopeDefs) }
            }
    }

    private fun writeScope(scope: CachedScope, scopeDefinitions: List<CachedDefinition>) {
        writeln(generateScopeHeader(scope))
        scopeDefinitions.forEach { def ->
            val prefix = generateDefinitionPrefix(def)
            definitionWriter.writeDefinition(def, isExternalDefinition = false, prefix = prefix)
        }
        writeln(generateScopeFooter())
    }

    private fun generateScopeHeader(scope: CachedScope): String {
        return when (scope) {
            is CachedScope.ClassScope -> {
                val qualifiedName = scope.qualifiedName.filterForbiddenKeywords()
                "${TAB}scope<$qualifiedName> {"
            }
            is CachedScope.ArchetypeScope -> {
                "${TAB}${scope.name} {"
            }
            is CachedScope.StringScope -> "${TAB}scope(org.koin.core.qualifier.StringQualifier(\"${scope.name}\")) {"
        }
    }

    private fun generateScopeFooter(): String = "${TAB}}"

    private fun writeExternalDefinitionCalls() {
        val externalDefs = module.externalDefinitions.sortedBy { it.name }
        if (externalDefs.isNotEmpty()) {
            writeln(TAB + externalDefs.joinToString(separator = "\n${TAB}") { "${it.name}()" })
        }
    }

    private fun writeModuleFooterWarning() {
        writeln("//DefaultModule generation is disabled. Use arg(\"KOIN_DEFAULT_MODULE\",\"true\") KSP option to activate DefaultModule generation.")
    }

    private fun writeModuleFooter(closeBrackets: Boolean = true) {
        if (module.isDefault) {
            writeln(DEFAULT_MODULE_FOOTER)
        } else {
            if (closeBrackets) {
                writeln(MODULE_FOOTER)
            }
            val isExpectAndEmpty = module.isExpect && definitions.isEmpty()
            val actualKeyword = when {
                module.isActual -> "actual "
                isExpectAndEmpty -> "expect "
                else -> ""
            }

            val visibilityString = module.visibility.toSourceString()
            val returnedValue = if (!isExpectAndEmpty) " get() = $generatedField" else ""
            writeln("$actualKeyword${visibilityString}val $modulePath.module : org.koin.core.module.Module${returnedValue}")
        }
    }

    private fun generateDefinitionPrefix(def: CachedDefinition): String {
        return when (def) {
            is CachedDefinition.ClassDefinition -> "${def.packageNamePrefix}${def.className}"
            is CachedDefinition.FunctionDefinition -> {
                if (def.isClassFunction) {
                    "$MODULE_INSTANCE.${def.functionName}"
                } else {
                    "${def.packageNamePrefix}${def.functionName}"
                }
            }
        }
    }

    companion object {
        const val MODULE_INSTANCE = "moduleInstance"
    }
}
