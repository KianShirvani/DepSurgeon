package io.github.kianshirvani.depsurgeon

import org.gradle.api.file.DirectoryProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import javax.inject.Inject

abstract class DepSurgeonExtension @Inject constructor(objects: ObjectFactory) {

    /** Directory where DepSurgeon reports are written. Default: build/reports/depsurgeon/ */
    val outputDir: DirectoryProperty = objects.directoryProperty()

    /**
     * GAV patterns for dependencies that must never be suggested for removal.
     * Example: listOf("org.springframework:*", "com.google.guava:guava")
     * Used by Track B/C for consolidation constraints.
     */
    val pinnedDependencies: ListProperty<String> = objects.listProperty(String::class.java)

    init {
        pinnedDependencies.convention(emptyList())
    }
}
