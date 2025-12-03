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

import com.google.devtools.ksp.processing.KSPLogger
import org.koin.compiler.cache.*
import org.koin.compiler.generator.ext.appendText
import org.koin.compiler.metadata.KoinMetaData
import org.koin.compiler.metadata.KoinMetaData.Module.Companion.DEFINE_PREFIX
import org.koin.compiler.metadata.SINGLE
import org.koin.compiler.metadata.camelCase
import org.koin.compiler.scanner.ext.filterForbiddenKeywords
import java.io.OutputStream

class CachedDefinitionWriter(
    private val fileStream: OutputStream,
    private val logger: KSPLogger
) {
    private fun write(s: String) { fileStream.appendText(s) }
    private fun writeln(s: String) = write("$s\n")

    fun writeDefinition(def: CachedDefinition, isExternalDefinition: Boolean = false, prefix: String) {
        if (def.isActual.not()) {
            logger.logging("write cached definition ${def.label} ...")

            val param = def.parameters.generateParamFunction()
            val ctor = generateConstructor(def, def.parameters)
            val binds = generateBindings(def.bindings)
            val qualifier = def.qualifier.generateQualifier()
            val createAtStart = if (isType(def, SINGLE) && def.isCreatedAtStart == true) {
                if (qualifier == "") CREATED_AT_START else ",$CREATED_AT_START"
            } else ""
            val space = if (def.scope != null) TAB + TAB else TAB

            if (isExternalDefinition) {
                writeExternalDefinitionFunction(def, qualifier, createAtStart, param, prefix, ctor, binds, def.scope)
            } else {
                writeDefinitionLine(space, def, qualifier, createAtStart, param, prefix, ctor, binds)
            }
        } else {
            logger.logging("skip ${def.label} - isExpect")
        }
    }

    private fun isType(def: CachedDefinition, keyword: org.koin.compiler.metadata.DefinitionAnnotation): Boolean {
        return def.keyword == keyword
    }

    private fun writeDefinitionLine(
        space: String,
        def: CachedDefinition,
        qualifier: String,
        createAtStart: String,
        param: String,
        prefix: String,
        ctor: String,
        binds: String
    ) {
        val cast = if (def is CachedDefinition.ClassDefinition && def.isMonitored) " as ${def.packageNamePrefix}${def.className}" else ""
        writeln("$space${def.keyword.keyword}($qualifier$createAtStart) { ${param}${prefix}$ctor$cast} $binds")
    }

    private fun writeExternalDefinitionFunction(
        def: CachedDefinition,
        qualifier: String,
        createAtStart: String,
        param: String,
        prefix: String,
        ctor: String,
        binds: String,
        scope: CachedScope?
    ) {
        val cast = if (def is CachedDefinition.ClassDefinition && def.isMonitored) " as ${def.packageNamePrefix}${def.className}" else ""
        val definitionString = "${def.keyword.keyword}($qualifier$createAtStart) { ${param}${prefix}$ctor$cast } $binds"
        val scopeDefinitionString = if (scope == null) {
            definitionString
        } else {
            if (scope is CachedScope.ArchetypeScope) {
                "${scope.getValue()}{ $definitionString }"
            } else {
                "scope<${scope.getValue()}>{ $definitionString }"
            }
        }
        writeln("@ExternalDefinition(\"${def.packageName}\")")
        writeln("public fun Module.$DEFINE_PREFIX${def.packageName.camelCase()}${def.label}() : Unit { $scopeDefinitionString }")
    }

    private fun List<CachedParameter>.generateParamFunction(): String {
        return if (any { it is CachedParameter.ParameterInject }) {
            val injectedParams = filter { it is CachedParameter.ParameterInject && it.name != null && !it.hasDefault }
            if (injectedParams.isNotEmpty()) {
                injectedParams.joinToString(",", "(", ") -> ") { param ->
                    val nullable = if (param.nullable) "?" else ""
                    val type = param.typeQualifiedName
                    val typeArgs = if (param.typeArguments.isNotEmpty()) {
                        param.typeArguments.joinToString(",", prefix = "<", postfix = ">")
                    } else ""
                    "${param.name} : ${type}$typeArgs$nullable"
                }
            } else "_ -> "
        } else "_ -> "
    }

    private fun String?.generateQualifier(): String = when {
        this == "\"null\"" -> ""
        this == "null" -> ""
        !this.isNullOrBlank() -> "qualifier=org.koin.core.qualifier.StringQualifier(\"$this\")"
        else -> ""
    }

    private val BLOCKED_TYPES = listOf("Any", "ViewModel", "CoroutineWorker", "ListenableWorker")

    private fun generateBindings(bindings: List<CachedBinding>): String {
        val validBindings = bindings.filter { it.simpleName !in BLOCKED_TYPES }

        return when {
            validBindings.isEmpty() -> ""
            validBindings.size == 1 -> {
                val generateBinding = generateBinding(validBindings.first())
                "bind($generateBinding)"
            }
            else -> validBindings.joinToString(prefix = "binds(arrayOf(", separator = ",", postfix = "))") {
                generateBinding(it)
            }
        }
    }

    private fun generateBinding(binding: CachedBinding): String {
        val packageName = binding.packageName.filterForbiddenKeywords()
        return if (binding.parentNames.isNotEmpty()) {
            val parentNames = binding.parentNames.joinToString(".")
            if (packageName.isNotEmpty()) "$packageName.$parentNames.${binding.simpleName}::class" else "$parentNames.${binding.simpleName}::class"
        } else {
            if (packageName.isNotEmpty()) "$packageName.${binding.simpleName}::class" else "${binding.simpleName}::class"
        }
    }

    private fun generateConstructor(def: CachedDefinition, constructorParameters: List<CachedParameter>): String {
        warnDefaultValues(constructorParameters, def)
        val paramsWithoutDefaultValues = constructorParameters.filter { !it.hasDefault || it is CachedParameter.Property }
        return paramsWithoutDefaultValues.joinToString(prefix = "(", separator = ",", postfix = ")") { ctorParam ->
            val isNullable: Boolean = ctorParam.nullable
            when (ctorParam) {
                is CachedParameter.Dependency -> {
                    if (ctorParam.isKoinScope) {
                        "this"
                    } else {
                        val scopeId = ctorParam.scopeId
                        val keyword = when (ctorParam.kind) {
                            KoinMetaData.DependencyKind.Lazy -> "inject"
                            KoinMetaData.DependencyKind.List -> "getAll"
                            else -> "get"
                        }
                        val qualifier = ctorParam.qualifier?.let { "qualifier=org.koin.core.qualifier.StringQualifier(\"${it}\")" } ?: ""
                        val operator = if (isNullable && ctorParam.kind != KoinMetaData.DependencyKind.List) "${keyword}OrNull($qualifier)" else "$keyword($qualifier)"
                        val scopedOperator = scopeId?.let { "getScope(\"$scopeId\").$operator" } ?: operator
                        if (ctorParam.name == null) scopedOperator else "${ctorParam.name}=$scopedOperator"
                    }
                }
                is CachedParameter.ParameterInject -> ctorParam.name!!
                is CachedParameter.Property -> {
                    val defaultValue = if (ctorParam.defaultValueField != null) ",${ctorParam.defaultValueField}" else ""
                    if (!isNullable) "getProperty(\"${ctorParam.value}\"$defaultValue)" else "getPropertyOrNull(\"${ctorParam.value}\",$defaultValue)"
                }
            }
        }
    }

    private fun warnDefaultValues(constructorParameters: List<CachedParameter>, def: CachedDefinition) {
        constructorParameters.filter { it.hasDefault && it is CachedParameter.Dependency }
            .forEach { ctorParam ->
                if (ctorParam.hasDefault) {
                    logger.warn("Definition ${def.packageName}.${def.label} is using parameter '${ctorParam.name}' with default value. Injection is skipped for this parameter.")
                }
            }
    }

    companion object {
        const val TAB = "\t"
        const val CREATED_AT_START = "createdAtStart=true"
    }
}
