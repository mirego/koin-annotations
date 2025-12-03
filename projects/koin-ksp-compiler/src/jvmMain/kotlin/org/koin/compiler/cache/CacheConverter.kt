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

import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSType
import org.koin.compiler.metadata.KoinMetaData
import org.koin.compiler.scanner.ext.filterForbiddenKeywords

object CacheConverter {

    fun convertModule(module: KoinMetaData.Module): CachedModule {
        return CachedModule(
            packageName = StringCache.internPackage(module.packageName),
            name = module.name,
            componentsScan = module.componentsScan.map { it.packageName }.toSet(),
            visibility = module.visibility,
            isDefault = module.isDefault,
            isExpect = module.isExpect,
            isActual = module.isActual,
            isSplit = module.isSplit,
            type = module.type,
            includes = module.includes?.map { convertModuleInclude(it) },
            configurationTags = module.configurationTags?.map { it.name }?.toSet(),
            isCreatedAtStart = module.isCreatedAtStart,
            externalDefinitions = module.externalDefinitions.map {
                CachedExternalDefinition(it.targetPackage, it.name)
            }.toMutableList()
        )
    }

    fun convertModuleInclude(include: KoinMetaData.ModuleInclude): CachedModuleInclude {
        return CachedModuleInclude(
            packageName = include.packageName,
            className = include.className,
            isExpect = include.isExpect,
            isActual = include.isActual,
            isObject = include.isObject
        )
    }

    fun convertApplication(app: KoinMetaData.Application): CachedApplication {
        return CachedApplication(
            packageName = app.packageName,
            name = app.name,
            configurationTags = app.configurationTags.map { it.name }.toSet(),
            type = app.type,
            visibility = app.visibility,
            moduleIncludes = app.moduleIncludes?.map { convertModuleInclude(it) },
            configurations = app.configurations?.map { convertConfiguration(it) }
        )
    }

    fun convertConfiguration(config: KoinMetaData.Configuration): CachedConfiguration {
        return CachedConfiguration(
            name = config.name,
            modules = config.modules.map { convertModuleInclude(it) }
        )
    }

    fun convertDefinition(definition: KoinMetaData.Definition, moduleKey: String): CachedDefinition {
        val cachedBindings = definition.bindings.map { convertBinding(it) }
        val cachedScope = definition.scope?.let { convertScope(it) }
        val cachedParameters = definition.parameters.map { convertParameter(it) }

        return when (definition) {
            is KoinMetaData.Definition.ClassDefinition -> CachedDefinition.ClassDefinition(
                label = definition.label,
                packageName = StringCache.internPackage(definition.packageName),
                qualifier = definition.qualifier,
                isCreatedAtStart = definition.isCreatedAtStart,
                keyword = definition.keyword,
                bindings = cachedBindings,
                scope = cachedScope,
                isExpect = definition.isExpect,
                isActual = definition.isActual,
                isMonitored = definition.isMonitored,
                parameters = cachedParameters,
                targetModuleKey = moduleKey,
                className = definition.className
            )
            is KoinMetaData.Definition.FunctionDefinition -> CachedDefinition.FunctionDefinition(
                label = definition.label,
                packageName = StringCache.internPackage(definition.packageName),
                qualifier = definition.qualifier,
                isCreatedAtStart = definition.isCreatedAtStart,
                keyword = definition.keyword,
                bindings = cachedBindings,
                scope = cachedScope,
                isExpect = definition.isExpect,
                isActual = definition.isActual,
                isMonitored = definition.isMonitored,
                parameters = cachedParameters,
                targetModuleKey = moduleKey,
                functionName = definition.functionName,
                isClassFunction = definition.isClassFunction
            )
        }
    }

    fun convertBinding(declaration: KSDeclaration): CachedBinding {
        val packageName = StringCache.internPackage(declaration.packageName.asString().filterForbiddenKeywords())
        val simpleName = declaration.simpleName.asString()
        val parentNames = getParentDeclarationNames(declaration)

        return CachedBinding(
            packageName = packageName,
            simpleName = simpleName,
            parentNames = parentNames
        )
    }

    private fun getParentDeclarationNames(declaration: KSDeclaration): List<String> {
        val parents = mutableListOf<String>()
        var parent = declaration.parentDeclaration
        while (parent != null) {
            parents.add(parent.simpleName.asString())
            parent = parent.parentDeclaration
        }
        return parents.reversed()
    }

    fun convertScope(scope: KoinMetaData.Scope): CachedScope {
        return when (scope) {
            is KoinMetaData.Scope.ArchetypeScope -> CachedScope.ArchetypeScope(scope.name)
            is KoinMetaData.Scope.ClassScope -> {
                val type = scope.type
                val qualifiedName = "${type.packageName.asString()}.${type.simpleName.asString()}"
                CachedScope.ClassScope(qualifiedName)
            }
            is KoinMetaData.Scope.StringScope -> CachedScope.StringScope(scope.name)
        }
    }

    fun convertParameter(param: KoinMetaData.DefinitionParameter): CachedParameter {
        val typeQualifiedName = param.type.declaration.qualifiedName?.asString() ?: ""
        val typeArguments = extractTypeArguments(param.type)

        return when (param) {
            is KoinMetaData.DefinitionParameter.Dependency -> CachedParameter.Dependency(
                name = param.name,
                nullable = param.isNullable,
                hasDefault = param.hasDefault,
                typeQualifiedName = typeQualifiedName,
                typeArguments = typeArguments,
                kind = param.kind,
                qualifier = param.qualifier,
                scopeId = param.scopeId,
                isKoinScope = param.isKoinScope,
                alreadyProvided = param.alreadyProvided
            )
            is KoinMetaData.DefinitionParameter.ParameterInject -> CachedParameter.ParameterInject(
                name = param.name,
                nullable = param.isNullable,
                hasDefault = param.hasDefault,
                typeQualifiedName = typeQualifiedName,
                typeArguments = typeArguments
            )
            is KoinMetaData.DefinitionParameter.Property -> CachedParameter.Property(
                name = param.name,
                nullable = param.isNullable,
                hasDefault = param.hasDefault,
                typeQualifiedName = typeQualifiedName,
                typeArguments = typeArguments,
                value = param.value,
                defaultValueId = param.defaultValue?.id,
                defaultValueField = param.defaultValue?.field
            )
        }
    }

    private fun extractTypeArguments(type: KSType): List<String> {
        return if (type.arguments.isNotEmpty()) {
            type.arguments.mapNotNull { arg ->
                arg.type?.resolve()?.declaration?.qualifiedName?.asString()
            }
        } else {
            emptyList()
        }
    }
}
