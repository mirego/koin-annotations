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
package org.koin.compiler.cache

import com.google.devtools.ksp.symbol.Visibility
import org.koin.compiler.metadata.DefinitionAnnotation
import org.koin.compiler.metadata.KoinMetaData

sealed class CachedParameter(
    open val name: String?,
    open val nullable: Boolean,
    open val hasDefault: Boolean,
    open val typeQualifiedName: String,
    open val typeArguments: List<String>
) {
    data class Dependency(
        override val name: String?,
        override val nullable: Boolean,
        override val hasDefault: Boolean,
        override val typeQualifiedName: String,
        override val typeArguments: List<String>,
        val kind: KoinMetaData.DependencyKind,
        val qualifier: String?,
        val scopeId: String?,
        val isKoinScope: Boolean,
        val alreadyProvided: Boolean
    ) : CachedParameter(name, nullable, hasDefault, typeQualifiedName, typeArguments)

    data class ParameterInject(
        override val name: String?,
        override val nullable: Boolean,
        override val hasDefault: Boolean,
        override val typeQualifiedName: String,
        override val typeArguments: List<String>
    ) : CachedParameter(name, nullable, hasDefault, typeQualifiedName, typeArguments)

    data class Property(
        override val name: String?,
        override val nullable: Boolean,
        override val hasDefault: Boolean,
        override val typeQualifiedName: String,
        override val typeArguments: List<String>,
        val value: String?,
        val defaultValueId: String?,
        val defaultValueField: String?
    ) : CachedParameter(name, nullable, hasDefault, typeQualifiedName, typeArguments)
}

sealed class CachedScope {
    abstract fun getValue(): String

    data class ArchetypeScope(val name: String) : CachedScope() {
        override fun getValue(): String = name
    }

    data class ClassScope(val qualifiedName: String) : CachedScope() {
        override fun getValue(): String = qualifiedName
    }

    data class StringScope(val name: String) : CachedScope() {
        override fun getValue(): String = name
    }
}

data class CachedBinding(
    val packageName: String,
    val simpleName: String,
    val parentNames: List<String> = emptyList()
) {
    val qualifiedName: String
        get() = if (parentNames.isNotEmpty()) {
            val parentPath = parentNames.joinToString(".")
            if (packageName.isNotEmpty()) "$packageName.$parentPath.$simpleName" else "$parentPath.$simpleName"
        } else {
            if (packageName.isNotEmpty()) "$packageName.$simpleName" else simpleName
        }
}

sealed class CachedDefinition(
    open val label: String,
    open val packageName: String,
    open val qualifier: String?,
    open val isCreatedAtStart: Boolean?,
    open val keyword: DefinitionAnnotation,
    open val bindings: List<CachedBinding>,
    open val scope: CachedScope?,
    open val isExpect: Boolean,
    open val isActual: Boolean,
    open val isMonitored: Boolean,
    open val parameters: List<CachedParameter>,
    open val targetModuleKey: String
) {
    val packageNamePrefix: String get() = if (packageName.isEmpty()) "" else "${packageName}."

    data class ClassDefinition(
        override val label: String,
        override val packageName: String,
        override val qualifier: String?,
        override val isCreatedAtStart: Boolean?,
        override val keyword: DefinitionAnnotation,
        override val bindings: List<CachedBinding>,
        override val scope: CachedScope?,
        override val isExpect: Boolean,
        override val isActual: Boolean,
        override val isMonitored: Boolean,
        override val parameters: List<CachedParameter>,
        override val targetModuleKey: String,
        val className: String
    ) : CachedDefinition(label, packageName, qualifier, isCreatedAtStart, keyword, bindings, scope, isExpect, isActual, isMonitored, parameters, targetModuleKey)

    data class FunctionDefinition(
        override val label: String,
        override val packageName: String,
        override val qualifier: String?,
        override val isCreatedAtStart: Boolean?,
        override val keyword: DefinitionAnnotation,
        override val bindings: List<CachedBinding>,
        override val scope: CachedScope?,
        override val isExpect: Boolean,
        override val isActual: Boolean,
        override val isMonitored: Boolean,
        override val parameters: List<CachedParameter>,
        override val targetModuleKey: String,
        val functionName: String,
        val isClassFunction: Boolean
    ) : CachedDefinition(label, packageName, qualifier, isCreatedAtStart, keyword, bindings, scope, isExpect, isActual, isMonitored, parameters, targetModuleKey)
}

data class CachedModuleInclude(
    val packageName: String,
    val className: String,
    val isExpect: Boolean,
    val isActual: Boolean,
    val isObject: Boolean
)

data class CachedExternalDefinition(
    val targetPackage: String,
    val name: String
)

data class CachedModule(
    val packageName: String,
    val name: String,
    val componentsScan: Set<String>,
    val visibility: Visibility,
    val isDefault: Boolean,
    val isExpect: Boolean,
    val isActual: Boolean,
    val isSplit: Boolean,
    val type: KoinMetaData.ModuleType,
    val includes: List<CachedModuleInclude>?,
    val configurationTags: Set<String>?,
    val isCreatedAtStart: Boolean?,
    val externalDefinitions: MutableList<CachedExternalDefinition> = mutableListOf()
) {
    val fullpath: String = "$packageName.$name"
    val key: String = fullpath

    fun acceptDefinition(defPackageName: String): Boolean {
        return componentsScan.any { scanPackage ->
            when {
                scanPackage.isNotEmpty() -> defPackageName.contains(scanPackage, ignoreCase = true) ||
                        scanPackage.contains("*") && defPackageName.matchesGlob(scanPackage)
                scanPackage.isEmpty() -> defPackageName.contains(packageName, ignoreCase = true)
                else -> false
            }
        }
    }

    private fun String.matchesGlob(pattern: String): Boolean {
        val regex = pattern
            .replace(".", "\\.")
            .replace("*", ".*")
            .toRegex(RegexOption.IGNORE_CASE)
        return regex.matches(this)
    }
}

data class CachedConfiguration(
    val name: String,
    val modules: List<CachedModuleInclude>
)

data class CachedApplication(
    val packageName: String,
    val name: String,
    val configurationTags: Set<String>,
    val type: KoinMetaData.ModuleType,
    val visibility: Visibility,
    val moduleIncludes: List<CachedModuleInclude>?,
    val configurations: List<CachedConfiguration>? = null
) {
    val fullpath: String get() = "$packageName.$name"
    val hashId: String get() = fullpath.hashCode().let { kotlin.math.abs(it).toString(36) }
}
