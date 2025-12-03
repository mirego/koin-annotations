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

import com.google.devtools.ksp.processing.KSPLogger
import java.util.concurrent.atomic.AtomicInteger

class CacheMetrics {
    val cacheHits = AtomicInteger(0)
    val cacheMisses = AtomicInteger(0)
    val modulesAdded = AtomicInteger(0)
    val definitionsAdded = AtomicInteger(0)
    val definitionsDuplicated = AtomicInteger(0)
    val applicationsAdded = AtomicInteger(0)

    fun recordCacheHit() {
        cacheHits.incrementAndGet()
    }

    fun recordCacheMiss() {
        cacheMisses.incrementAndGet()
    }

    fun recordModuleAdded() {
        modulesAdded.incrementAndGet()
    }

    fun recordDefinitionAdded() {
        definitionsAdded.incrementAndGet()
    }

    fun recordDefinitionDuplicated() {
        definitionsDuplicated.incrementAndGet()
    }

    fun recordApplicationAdded() {
        applicationsAdded.incrementAndGet()
    }

    fun reset() {
        cacheHits.set(0)
        cacheMisses.set(0)
        modulesAdded.set(0)
        definitionsAdded.set(0)
        definitionsDuplicated.set(0)
        applicationsAdded.set(0)
    }

    fun report(logger: KSPLogger) {
        val totalLookups = cacheHits.get() + cacheMisses.get()
        if (totalLookups > 0 || definitionsAdded.get() > 0) {
            val hitRate = if (totalLookups > 0) {
                "%.1f%%".format((cacheHits.get().toDouble() / totalLookups) * 100)
            } else "N/A"

            logger.logging(
                "KSP Cache Stats: " +
                "lookups=${totalLookups} (hits=${cacheHits.get()}, misses=${cacheMisses.get()}, rate=$hitRate), " +
                "modules=${modulesAdded.get()}, " +
                "definitions=${definitionsAdded.get()} (dupes=${definitionsDuplicated.get()}), " +
                "applications=${applicationsAdded.get()}"
            )
        }
    }

    companion object {
        val INSTANCE = CacheMetrics()
    }
}
