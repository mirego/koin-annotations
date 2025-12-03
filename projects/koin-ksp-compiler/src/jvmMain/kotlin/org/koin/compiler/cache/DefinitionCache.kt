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

class DefinitionCache(
    private val metrics: CacheMetrics = CacheMetrics.INSTANCE
) {
    private val modules = HashMap<String, CachedModule>(16)
    private val definitions = ArrayList<CachedDefinition>(256)
    private val processedDefinitionKeys = HashSet<String>(256)
    private val applications = ArrayList<CachedApplication>(4)
    private val processedAppKeys = HashSet<String>(4)

    fun addModule(module: CachedModule) {
        modules[module.key] = module
        metrics.recordModuleAdded()
    }

    fun getModule(key: String): CachedModule? = modules[key]

    fun getAllModules(): List<CachedModule> = modules.values.toList()

    fun addDefinition(definition: CachedDefinition): Boolean {
        val key = generateDefinitionKey(definition)
        if (key in processedDefinitionKeys) {
            metrics.recordDefinitionDuplicated()
            return false
        }
        processedDefinitionKeys.add(key)
        definitions.add(definition)
        metrics.recordDefinitionAdded()
        return true
    }

    fun getDefinitionsForModule(moduleKey: String): List<CachedDefinition> {
        return definitions.filter { it.targetModuleKey == moduleKey }
    }

    fun getAllDefinitions(): List<CachedDefinition> = definitions.toList()

    fun findModuleForPackage(defPackageName: String): CachedModule? {
        val result = modules.values.find { module ->
            !module.isDefault && module.acceptDefinition(defPackageName)
        }
        if (result != null) {
            metrics.recordCacheHit()
        } else {
            metrics.recordCacheMiss()
        }
        return result
    }

    fun getMetrics(): CacheMetrics = metrics

    fun hasData(): Boolean = modules.isNotEmpty() || definitions.isNotEmpty()

    fun hasModule(key: String): Boolean = modules.containsKey(key)

    fun clear() {
        modules.clear()
        definitions.clear()
        processedDefinitionKeys.clear()
        applications.clear()
        processedAppKeys.clear()
    }

    /**
     * Called when code generation is complete.
     * Clears caches if they exceed threshold to prevent memory leaks in long IDE sessions.
     */
    fun onBuildComplete(logger: com.google.devtools.ksp.processing.KSPLogger? = null) {
        // Report metrics before potential clear
        logger?.let { metrics.report(it) }

        // Clear if cache is large to prevent memory leaks
        if (definitions.size > CACHE_CLEAR_THRESHOLD) {
            logger?.logging("Clearing KSP cache after build (${definitions.size} definitions)")
            clear()
            StringCache.clear()
            metrics.reset()
        }
    }

    companion object {
        // Clear cache if it exceeds this size to prevent memory leaks
        private const val CACHE_CLEAR_THRESHOLD = 1000
    }

    private fun generateDefinitionKey(def: CachedDefinition): String {
        val scopeKey = def.scope?.getValue() ?: "no-scope"
        return "${def.packageName}|${def.label}|$scopeKey|${def.isExpect}"
    }

    fun getDefaultModule(): CachedModule? = modules.values.find { it.isDefault }

    fun getDefaultModuleDefinitions(): List<CachedDefinition> {
        val defaultModule = getDefaultModule()
        return if (defaultModule != null) {
            getDefinitionsForModule(defaultModule.key)
        } else {
            definitions.filter { it.targetModuleKey.isEmpty() || it.targetModuleKey == ".defaultModule" }
        }
    }

    fun addApplication(app: CachedApplication): Boolean {
        if (app.fullpath in processedAppKeys) {
            return false
        }
        processedAppKeys.add(app.fullpath)
        applications.add(app)
        metrics.recordApplicationAdded()
        return true
    }

    fun getAllApplications(): List<CachedApplication> = applications.toList()

    fun hasApplications(): Boolean = applications.isNotEmpty()
}
