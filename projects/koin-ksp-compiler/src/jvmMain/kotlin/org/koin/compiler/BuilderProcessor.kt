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
package org.koin.compiler

import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.KSAnnotated
import org.koin.compiler.KspOptions.*
import org.koin.compiler.cache.CacheConverter
import org.koin.compiler.cache.DefinitionCache
import org.koin.compiler.generator.CachedApplicationWriter
import org.koin.compiler.generator.CachedModuleWriter
import org.koin.compiler.generator.GenerationConfig
import org.koin.compiler.generator.KoinCodeGenerator
import org.koin.compiler.generator.generateProxies
import org.koin.compiler.metadata.KOIN_VIEWMODEL
import org.koin.compiler.metadata.KoinMetaData
import org.koin.compiler.metadata.tag.KoinTagWriter
import org.koin.compiler.metadata.tag.TagResolver
import org.koin.compiler.scanner.KoinMetaDataScanner
import org.koin.compiler.scanner.KoinTagMetaDataScanner
import org.koin.compiler.verify.KoinConfigChecker
import kotlin.time.TimeSource.Monotonic.markNow

class BuilderProcessor(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger,
    private val options: Map<String, String>
) : SymbolProcessor {

    private val tagResolver = TagResolver()
    private val isViewModelMPActive = isKoinViewModelMPActive()
    private val koinCodeGenerator = KoinCodeGenerator(codeGenerator, logger, isViewModelMPActive, tagResolver)
    private val koinMetaDataScanner = KoinMetaDataScanner(logger)
    private val metaTagScanner = KoinTagMetaDataScanner(logger)

    private val definitionCache = DefinitionCache()
    private var codeAlreadyGenerated = false

    override fun process(resolver: Resolver): List<KSAnnotated> {
        initComponents(resolver)

        val doLogTimes = doLogTimes()

        GenerationConfig.setGenerationPath(getCustomGenerationPackage())

        val mainTime = if (doLogTimes) markNow() else null
        logger.logging("Scan symbols ...")

        val invalidSymbols = koinMetaDataScanner.findInvalidSymbols(resolver)
        val isFinalRound = invalidSymbols.isEmpty()

        if (invalidSymbols.isNotEmpty()) {
            logger.logging("Invalid symbols found (${invalidSymbols.size}), will process valid symbols and defer invalid ones")
        }

        val defaultModule = KoinMetaData.Module(
            packageName = "",
            name = "defaultModule",
            isDefault = true,
        )

        val cachedModules = definitionCache.getAllModules()
        val preexistingModules = if (cachedModules.isNotEmpty()) {
            logger.logging("Multi-round processing: Recreating ${cachedModules.size} modules from cache for definition matching")
            cachedModules.map { cached ->
                KoinMetaData.Module(
                    packageName = cached.packageName,
                    name = cached.name,
                    componentsScan = cached.componentsScan.map { KoinMetaData.Module.ComponentScan(it) }.toSet()
                ).also {
                    it.alreadyGenerated = true
                }
            }
        } else {
            emptyList()
        }

        logger.logging("Build metadata ...")
        val moduleList = koinMetaDataScanner.scanKoinModulesAndDefinitions(
            defaultModule,
            resolver,
            preexistingModules
        )

        moduleList.filter { !it.isDefault }.forEach { module ->
            if (!definitionCache.hasModule(module.fullpath)) {
                val cachedModule = CacheConverter.convertModule(module)
                definitionCache.addModule(cachedModule)
                logger.logging("Cached module: ${module.fullpath}")
            }
        }

        moduleList.forEach { module ->
            val moduleKey = module.fullpath
            module.definitions.forEach { definition ->
                val cachedDef = CacheConverter.convertDefinition(definition, moduleKey)
                if (definitionCache.addDefinition(cachedDef)) {
                    logger.logging("Cached definition: ${definition.label} -> module ${moduleKey}")
                }
            }
        }

        defaultModule.definitions.forEach { definition ->
            val targetModule = definitionCache.findModuleForPackage(definition.packageName)
            val moduleKey = targetModule?.key ?: defaultModule.fullpath
            val cachedDef = CacheConverter.convertDefinition(definition, moduleKey)
            if (definitionCache.addDefinition(cachedDef)) {
                logger.logging("Cached deferred definition: ${definition.label} -> module ${moduleKey}")
            }
        }

        val applications = koinMetaDataScanner.scanApplicationsAndConfigurations(
            resolver,
            moduleList
        )

        applications.forEach { app ->
            val cachedApp = CacheConverter.convertApplication(app)
            if (definitionCache.addApplication(cachedApp)) {
                logger.logging("Cached application: ${app.fullpath}")
            }
        }

        val doExportDefinitions = doExportDefinitions()

        val monitoredDefinitions = (moduleList+defaultModule).flatMap { it.definitions }.filter { it.isMonitored }.filterIsInstance<KoinMetaData.Definition.ClassDefinition>()
        koinCodeGenerator.generateProxies(monitoredDefinitions)

        logger.logging("Generate code ...")

        if (isFinalRound && definitionCache.hasData() && !codeAlreadyGenerated) {
            logger.logging("Final round: Generating all modules from cache...")
            generateAllFromCache(doExportDefinitions)
            definitionCache.getAllApplications().forEach { cachedApp ->
                logger.logging("Generating application: ${cachedApp.fullpath}")
                CachedApplicationWriter(codeGenerator, cachedApp, definitionCache, logger, isViewModelMPActive).writeApplication()
            }
            codeAlreadyGenerated = true
        } else if (!isFinalRound) {
            logger.logging("Not final round (${invalidSymbols.size} invalid symbols), deferring code generation")
        }

        val isConfigCheckActive = isConfigCheckActive()

        if (isFinalRound && codeAlreadyGenerated) {
            val allDefinitions = moduleList.flatMap { it.definitions } + defaultModule.definitions
            tagResolver.batchCheckTagsExist(moduleList, allDefinitions, applications)

            KoinTagWriter(codeGenerator, logger, tagResolver)
                .writeAllTags(moduleList, defaultModule, applications)
        }

        if (doLogTimes && mainTime != null) {
            logger.warn("Koin Configuration Generated in ${mainTime.elapsedNow()}")
        }

        val isAlreadyGenerated = codeGenerator.generatedFile.isEmpty()

        if(isDefaultModuleActive() && !isAlreadyGenerated) {
            logger.warn("[Deprecation] 'defaultModule' generation is deprecated. Use KSP argument arg(\"KOIN_DEFAULT_MODULE\",\"true\") to activate default module generation.")
        }

        //TODO Configuration check is associated to a configuration & modules
        if (isConfigCheckActive && isAlreadyGenerated) {
            logger.warn("Koin Configuration Check ...")
            val checkTime = if (doLogTimes) markNow() else null

            val invalidsMetaSymbols = metaTagScanner.findInvalidSymbols()
            if (invalidsMetaSymbols.isNotEmpty()) {
                logger.logging("Invalid symbols found (${invalidsMetaSymbols.size}), waiting for next round")
                return invalidSymbols
            }

            KoinConfigChecker(logger, tagResolver).apply {
                verify(
                    metaTagScanner.findMetaModules(),
                    metaTagScanner.findMetaDefinitions()
                    )
            }

            if (doLogTimes && checkTime != null) {
                logger.warn("Koin Configuration Check done in ${checkTime.elapsedNow()}")
            }
        }
        return invalidSymbols
    }

    private fun generateAllFromCache(doExportDefinitions: Boolean) {
        val allCachedModules = definitionCache.getAllModules()

        allCachedModules.filter { !it.isDefault }.forEach { cachedModule ->
            val definitions = definitionCache.getDefinitionsForModule(cachedModule.key)
            logger.logging("Generating module ${cachedModule.key} with ${definitions.size} definitions")

            CachedModuleWriter(
                codeGenerator = codeGenerator,
                module = cachedModule,
                definitions = definitions,
                logger = logger,
                isViewModelMPActive = isViewModelMPActive,
                doExportDefinitions = doExportDefinitions
            ).writeModule()
        }

        val defaultModuleDefinitions = definitionCache.getDefaultModuleDefinitions()
        if (isDefaultModuleActive() || defaultModuleDefinitions.isNotEmpty()) {
            val defaultCachedModule = definitionCache.getDefaultModule() ?: org.koin.compiler.cache.CachedModule(
                packageName = "",
                name = "defaultModule",
                componentsScan = emptySet(),
                visibility = com.google.devtools.ksp.symbol.Visibility.PUBLIC,
                isDefault = true,
                isExpect = false,
                isActual = false,
                isSplit = false,
                type = KoinMetaData.ModuleType.CLASS,
                includes = null,
                configurationTags = null,
                isCreatedAtStart = null
            )

            if (defaultModuleDefinitions.isNotEmpty()) {
                logger.logging("Generating default module with ${defaultModuleDefinitions.size} definitions")
                CachedModuleWriter(
                    codeGenerator = codeGenerator,
                    module = defaultCachedModule,
                    definitions = defaultModuleDefinitions,
                    logger = logger,
                    isViewModelMPActive = isViewModelMPActive,
                    doExportDefinitions = doExportDefinitions,
                    generateDefaultModule = isDefaultModuleActive()
                ).writeModule()
            }
        }
    }

    private fun initComponents(resolver: Resolver) {
        tagResolver.resolver = resolver
        metaTagScanner.resolver = resolver
    }

    private fun isConfigCheckActive(): Boolean {
        return options.getOrDefault(KOIN_CONFIG_CHECK.name, "false") == true.toString()
    }

    // Allow to disable usage of ViewModel MP API and
    private fun isKoinViewModelMPActive(): Boolean {
        val option = options.getOrDefault(KOIN_USE_COMPOSE_VIEWMODEL.name, "true") == true.toString()
        if (!option) {
            logger.warn("[Deprecation] 'KOIN_USE_COMPOSE_VIEWMODEL' is now enabled by default. Please use 'KOIN_USE_COMPOSE_VIEWMODEL' = true, to activate latest ViewModel API with '${KOIN_VIEWMODEL.import}'")
        }
        return option
    }

    private fun isDefaultModuleActive(): Boolean {
        return options.getOrDefault(KOIN_DEFAULT_MODULE.name, "false") == true.toString()
    }

    private fun doLogTimes(): Boolean {
        return options.getOrDefault(KOIN_LOG_TIMES.name, "false") == true.toString()
    }

    private fun getCustomGenerationPackage(): String? {
        return options.getOrDefault(KOIN_GENERATION_PACKAGE.name, null)
    }

    private fun doExportDefinitions(): Boolean {
        return options.getOrDefault(KOIN_EXPORT_DEFINITIONS.name, "true") == true.toString()
    }
}

class BuilderProcessorProvider : SymbolProcessorProvider {
    override fun create(
        environment: SymbolProcessorEnvironment
    ): SymbolProcessor {
        return BuilderProcessor(environment.codeGenerator, environment.logger, environment.options)
    }
}
