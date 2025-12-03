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
package org.koin.compiler.scanner

import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.validate
import org.koin.compiler.generator.GenerationConfig
import org.koin.compiler.metadata.DEFINITION_ANNOTATION_LIST_TYPES
import org.koin.compiler.metadata.KoinMetaData
import org.koin.compiler.metadata.KoinMetaData.ModuleInclude
import org.koin.compiler.scanner.ext.getValueArgument
import org.koin.compiler.util.anyMatch
import org.koin.core.annotation.KoinApplication
import org.koin.core.annotation.Module
import org.koin.core.annotation.PropertyValue
import org.koin.meta.annotations.ExternalDefinition
import org.koin.meta.annotations.MetaModule
import kotlin.collections.component1
import kotlin.collections.component2

class KoinMetaDataScanner(
    private val logger: KSPLogger
) {

    private val applicationMetadataScanner = ApplicationScanner(logger)
    private val moduleMetadataScanner = ModuleScanner(logger)
    private val componentMetadataScanner = ClassComponentScanner(logger)
    private val functionMetadataScanner = FunctionComponentScanner(logger){ classFound ->
        val def = componentMetadataScanner.createClassDefinition(classFound)
        addToModule(def, defaultModule, currentIndex)
    }
    
    private lateinit var currentIndex: List<KoinMetaData.Module>
    private lateinit var defaultModule: KoinMetaData.Module

    private val processedDefinitionKeys = hashSetOf<String>()

    fun findInvalidSymbols(resolver: Resolver): List<KSAnnotated> {
        val invalidModuleSymbols = resolver.getInvalidSymbols<Module>()
        val invalidDefinitionSymbols = resolver.getInvalidDefinitionSymbols()

        val invalidSymbols = invalidModuleSymbols + invalidDefinitionSymbols
        if (invalidSymbols.isNotEmpty()) {
            logger.logging("Invalid definition symbols found.")
            logInvalidEntities(invalidSymbols)
            return invalidSymbols
        }

        return emptyList()
    }

    fun scanApplicationsAndConfigurations(
        resolver: Resolver,
        moduleList: List<KoinMetaData.Module>,
    ): List<KoinMetaData.Application> {
        val applications = scanClassApplications(resolver)
        return if (applications.isNotEmpty()){

            val activeConfigurations = applications.flatMap { it.configurationTags }.toSet()
            val configurations = extractAndBuildConfigurations(activeConfigurations, moduleList, resolver)

            // add configs content
            applications.map { application ->
                val configKeys = application.configurationTags
                application.copy(
                    configurations = configKeys.map { config -> configurations.first { it.name == config.name } }
                )
            }
        } else emptyList()
    }

    private fun extractAndBuildConfigurations(
        runningConfigurations: Set<KoinMetaData.ConfigurationTag>,
        moduleList: List<KoinMetaData.Module>,
        resolver: Resolver
    ): List<KoinMetaData.Configuration> {
        val localConfigurations = runningConfigurations.associateWith { config -> // Module to see any @Config
            moduleList.filter { if (it.configurationTags?.isNotEmpty() == true) config in it.configurationTags else false }
        }.toMutableMap()

        //check in meta modules
        val metaConfigurations = extractMetaModulesInConfigurations(resolver)

        // now associate all configs
        associateConfigurations(metaConfigurations, localConfigurations)

        return localConfigurations.mapToConfiguration()
    }

    private fun MutableMap<KoinMetaData.ConfigurationTag, List<KoinMetaData.Module>>.mapToConfiguration() : List<KoinMetaData.Configuration> {
        return map { (k,v) ->
            KoinMetaData.Configuration(
                k.name,v.map { ModuleInclude(packageName = it.packageName, className = it.name, isExpect = false, isActual = false, isObject = it.type.isObject) }
            )
        }
    }

    public fun extractMetaModulesInConfigurations(resolver: Resolver): Map<String, List<MetaModuleData>> {
        val metaModulesWithConfig = extractMetaModulesForConfig(resolver)

        val allMetaConfigs = metaModulesWithConfig.flatMap { it.configList }.distinct()
        val metaConfigurations = allMetaConfigs.associateWith { config ->
            metaModulesWithConfig.mapNotNull { if (config in it.configList) it else null }
        }
        return metaConfigurations
    }

    private fun associateConfigurations(
        metaConfigurations: Map<String, List<MetaModuleData>>,
        configurations: MutableMap<KoinMetaData.ConfigurationTag, List<KoinMetaData.Module>>
    ) {
        metaConfigurations.forEach { (configName, modulesName) ->
            val foundConfig = configurations[KoinMetaData.ConfigurationTag(configName)]
            if (foundConfig == null){
                logger.info("skip configuration '$configName' with $modulesName")
            }
            foundConfig?.let {
                val newList = modulesName.toSet().map { module ->
                    val moduleName = module.value
                    val lastDotIndex = moduleName.lastIndexOf('.')
                    val (packageName, moduleNameOnly) = if (lastDotIndex >= 0) {
                        moduleName.substring(0, lastDotIndex) to moduleName.substring(lastDotIndex + 1)
                    } else {
                        "" to moduleName
                    }
                    KoinMetaData.Module(packageName, moduleNameOnly, type = if(module.isObject) KoinMetaData.ModuleType.OBJECT else KoinMetaData.ModuleType.CLASS)
                }
                configurations[KoinMetaData.ConfigurationTag(configName)] = foundConfig + newList
            }
        }
    }

    data class MetaModuleData(val value : String, val configList : List<String>, val isObject : Boolean)

    // return Module <-> List<Config>
    private fun extractMetaModulesForConfig(resolver: Resolver): List<MetaModuleData> =
        resolver.getExternalMetaModulesSymbols()
            .mapNotNull { metaModule ->
                val annotation = metaModule.annotations.firstOrNull { it.shortName.asString() == MetaModule::class.simpleName!! }

                val value = annotation?.arguments?.getValueArgument()
                value?.let {
                    val configList = annotation.arguments.firstOrNull { it.name?.asString() == "configurations" }?.value as? ArrayList<String>
                            ?: emptyList()
                    val isObject = annotation.arguments.firstOrNull { it.name?.asString() == "isObject" }?.value as? Boolean ?: false

                    // keep only modules with config
                    if (configList.isNotEmpty()) {
                        MetaModuleData(
                            value,
                            configList,
                            isObject
                        )
                    } else null
                }
        }

    fun scanKoinModulesAndDefinitions(
        defaultModule: KoinMetaData.Module,
        resolver: Resolver,
        preexistingModules: List<KoinMetaData.Module> = emptyList()
    ): List<KoinMetaData.Module> {
        val scannedModules = scanClassModules(resolver)
        val moduleList = if (preexistingModules.isNotEmpty() && scannedModules.isEmpty()) {
            logger.logging("Using ${preexistingModules.size} pre-existing modules for definition scanning")
            preexistingModules
        } else {
            scannedModules
        }
        currentIndex = moduleList.generateScanComponentIndex()
        this.defaultModule = defaultModule
        lazyModuleCache.clear()

        scanClassComponents(resolver)
        scanFunctionComponents(resolver)
        scanDefaultProperties(currentIndex+defaultModule, resolver)
        scanExternalDefinitions(resolver)
        return moduleList
    }

    @OptIn(KspExperimental::class)
    fun reconstructModulesFromMetaTags(resolver: Resolver): List<KoinMetaData.Module> {
        logger.logging("Reconstructing modules from MetaModule tags...")
        return resolver.getDeclarationsFromPackage(GenerationConfig.getGenerationPath())
            .filter { a -> a.annotations.any { it.shortName.asString() == MetaModule::class.simpleName } }
            .mapNotNull { declaration ->
                val annotation = declaration.annotations.first { it.shortName.asString() == MetaModule::class.simpleName }
                val value = annotation.arguments.firstOrNull { it.name?.asString() == "value" }?.value as? String
                value?.let {
                    val lastDotIndex = it.lastIndexOf('.')
                    val (packageName, moduleName) = if (lastDotIndex >= 0) {
                        it.substring(0, lastDotIndex) to it.substring(lastDotIndex + 1)
                    } else {
                        "" to it
                    }
                    logger.logging("Reconstructed module: $packageName.$moduleName")
                    KoinMetaData.Module(
                        packageName = packageName,
                        name = moduleName,
                        componentsScan = setOf(KoinMetaData.Module.ComponentScan(""))
                    )
                }
            }.toList()
    }

    fun rescanDefinitionsWithModules(
        defaultModule: KoinMetaData.Module,
        moduleList: List<KoinMetaData.Module>,
        resolver: Resolver
    ) {
        logger.logging("Rescanning definitions with ${moduleList.size} reconstructed modules...")
        currentIndex = moduleList.generateScanComponentIndex()
        this.defaultModule = defaultModule
        lazyModuleCache.clear()

        scanClassComponents(resolver)
        scanFunctionComponents(resolver)
        scanDefaultProperties(currentIndex + defaultModule, resolver)
    }

    private fun scanDefaultProperties(
        index: List<KoinMetaData.Module>,
        resolver: Resolver
    ) {
        val propertyValues: List<KoinMetaData.PropertyValue> = resolver.getValidSymbols<PropertyValue>()
            .mapNotNull { def ->
            def.annotations
                .first { it.shortName.asString() == PropertyValue::class.simpleName }
                .let { a ->
                    val id = a.arguments.first().value?.toString()
                    val field = (a.parent as? KSDeclaration)
                    id?.let { field?.qualifiedName?.asString()?.let { KoinMetaData.PropertyValue(id = id ,  it) } }
                }
        }

        val allProperties = index
            .flatMap { it.definitions }
            .flatMap { it.parameters }
            .filterIsInstance<KoinMetaData.DefinitionParameter.Property>()

        //associate default values - optimized O(n) lookup instead of O(n*m)
        val propertyMap = allProperties.groupBy { it.value }
        propertyValues.forEach { propertyValue ->
            propertyMap[propertyValue.id]?.forEach { property ->
                property.defaultValue = propertyValue
            }
        }
    }

    private fun scanExternalDefinitions(
        resolver: Resolver
    ) {
        resolver.getExternalDefinitionSymbols()
            .filter { !it.isExpect }
            .mapNotNull { definitionDeclaration ->
                definitionDeclaration.annotations
                    .first { it.shortName.asString() == DEFINITION_ANNOTATION }.arguments.first().value?.toString()
                    ?.let { packageValue ->
                        KoinMetaData.ExternalDefinition(targetPackage = packageValue, name = definitionDeclaration.simpleName.asString())
                    }
            }
            .forEach { extDef ->
                val module = findModuleForDefinition(extDef.targetPackage, currentIndex, null)
                module?.externalDefinitions?.add(extDef)
            }
    }

    private fun scanClassApplications(resolver: Resolver): List<KoinMetaData.Application> {
        logger.logging("scan applications ...")
        return resolver.getValidSymbols<KoinApplication>()
            .filterIsInstance<KSClassDeclaration>()
            .map { applicationMetadataScanner.createClassApplication(it) }
            .toList()
    }

    private fun scanClassModules(resolver: Resolver): List<KoinMetaData.Module> {
        logger.logging("scan modules ...")
        return resolver.getValidSymbols<Module>()
            .filterIsInstance<KSClassDeclaration>()
            .map { moduleMetadataScanner.createClassModule(it) }
            .toList()
    }

    private fun List<KoinMetaData.Module>.generateScanComponentIndex(): List<KoinMetaData.Module> {
        val moduleList = hashMapOf<String, KoinMetaData.Module>()
        val emptyScanList = arrayListOf<KoinMetaData.Module>()
        forEach { module ->
            module.componentsScan.forEach { scan ->
                when (scan.packageName) {
                    "" -> emptyScanList.add(module)
                    else -> if (moduleList.anyMatch(scan.packageName)) {
                        if (module.isActual || !module.isExpect){
                            moduleList[scan.packageName] = module
                        }
                    } else {
                        moduleList[scan.packageName] = module
                    }
                }
            }
        }
        return moduleList.values + emptyScanList
    }

    private fun scanFunctionComponents(
        resolver: Resolver
    ) {
        logger.logging("scan functions ...")

        val definitions = resolver.getValidDefinitionSymbols()
            .filterIsInstance<KSFunctionDeclaration>()
            .mapNotNull { functionMetadataScanner.createFunctionDefinition(it) }
            .toList()

        definitions.forEach { addToModule(it, defaultModule, currentIndex) }
    }

    private fun scanClassComponents(
        resolver: Resolver
    ) {
        logger.logging("scan definitions ...")

        val definitions = resolver.getValidDefinitionSymbols()
            .filterIsInstance<KSClassDeclaration>()
            .map { componentMetadataScanner.createClassDefinition(it) }
            .toList()
        definitions.forEach { addToModule(it, defaultModule, currentIndex) }
    }

    private val lazyModuleCache = mutableMapOf<String, KoinMetaData.Module?>()

    private fun findModuleForDefinition(
        definitionPackage: String,
        modules: List<KoinMetaData.Module>,
        defaultModule: KoinMetaData.Module?
    ): KoinMetaData.Module? {
        if (lazyModuleCache.containsKey(definitionPackage)) {
            return lazyModuleCache[definitionPackage] ?: defaultModule
        }

        val foundModule = computeModuleForPackage(definitionPackage, modules)
        lazyModuleCache[definitionPackage] = foundModule
        return foundModule ?: defaultModule
    }

    private fun computeModuleForPackage(
        definitionPackage: String,
        modules: List<KoinMetaData.Module>
    ): KoinMetaData.Module? {
        for (module in modules) {
            for (scan in module.componentsScan) {
                if (scan.packageName.isNotEmpty() && scan.packageName == definitionPackage) {
                    return module
                }
            }
        }

        return modules.firstOrNull { it.acceptDefinition(definitionPackage) }
    }

    private fun addToModule(
        definition: KoinMetaData.Definition,
        defaultModule: KoinMetaData.Module,
        modules: List<KoinMetaData.Module>
    ) {
        val definitionPackage = definition.packageName
        var foundModule = findModuleForDefinition(definitionPackage, modules, defaultModule)!!

        if (foundModule != defaultModule && foundModule.alreadyGenerated == true) {
            logger.logging("Module '${foundModule.name}' already generated. Adding '$definitionPackage.${definition.label}' to defaultModule as external definition")
            foundModule = defaultModule
        }

        val definitionKey = generateDefinitionKey(definition, foundModule)
        if (definitionKey !in processedDefinitionKeys) {
            processedDefinitionKeys.add(definitionKey)
            if (foundModule == defaultModule) {
                logger.logging("No module found for '$definitionPackage.${definition.label}'. Definition is added to 'defaultModule'")
            }
            foundModule.definitions.add(definition)
        } else {
            logger.logging("skip addToModule - definition(class) -> $definition -> module $foundModule - already exists")
        }
    }

    private fun generateDefinitionKey(def: KoinMetaData.Definition, module: KoinMetaData.Module): String {
        val scopeKey = def.scope?.getValue() ?: "no-scope"
        return "${module.fullpath}|${def.packageName}|${def.label}|$scopeKey|${def.isExpect}"
    }

    private fun logInvalidEntities(classDeclarationList: List<KSAnnotated>) {
        classDeclarationList.forEach { logger.logging("Invalid entity: $it") }
    }

    private fun Resolver.getInvalidDefinitionSymbols(): List<KSAnnotated> {
        return DEFINITION_ANNOTATION_LIST_TYPES.flatMap { annotation ->
            this.getSymbolsWithAnnotation(annotation)
                .filter { !it.validate() }
        }
    }

    private fun Resolver.getValidDefinitionSymbols(): List<KSAnnotated> {
        return DEFINITION_ANNOTATION_LIST_TYPES.flatMap { annotation ->
            this.getSymbolsWithAnnotation(annotation)
                .filter { it.validate() }
        }
    }

    private inline fun <reified T> Resolver.getValidSymbols(): List<KSAnnotated> {
        return this.getSymbolsWithAnnotation(T::class.qualifiedName!!)
            .filter { it.validate() }
            .toList()
    }

    private inline fun <reified T> Resolver.getInvalidSymbols(): List<KSAnnotated> {
        return this.getSymbolsWithAnnotation(T::class.qualifiedName!!)
            .filter { !it.validate() }
            .toList()
    }

    @OptIn(KspExperimental::class)
    fun Resolver.getExternalMetaModulesSymbols(): List<KSDeclaration> {
        return this.getDeclarationsFromPackage(GenerationConfig.getGenerationPath())
            .filter { a -> a.annotations.any { it.shortName.asString() == MetaModule::class.java.simpleName!! } }
            .toList()
    }

    @OptIn(KspExperimental::class)
    private fun Resolver.getExternalDefinitionSymbols(): List<KSDeclaration> {
        return this.getDeclarationsFromPackage(GenerationConfig.getGenerationPath())
            .filter { a -> a.annotations.any { it.shortName.asString() == DEFINITION_ANNOTATION } }
            .toList()
    }

    companion object {
        private val DEFINITION_ANNOTATION = ExternalDefinition::class.simpleName
    }
}

