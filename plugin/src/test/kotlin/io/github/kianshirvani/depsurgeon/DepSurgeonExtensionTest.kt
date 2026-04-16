package io.github.kianshirvani.depsurgeon

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DepSurgeonExtensionTest {

    @Test
    fun `extension has empty pinned dependencies by default`() {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(DepSurgeonPlugin::class.java)

        val extension = project.extensions.getByType(DepSurgeonExtension::class.java)
        assertTrue(extension.pinnedDependencies.get().isEmpty())
    }
}
