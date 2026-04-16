package io.github.kianshirvani.depsurgeon

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class DepSurgeonPluginTest {

    @Test
    fun `plugin applies without error`() {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(DepSurgeonPlugin::class.java)

        assertNotNull(project.extensions.findByName("depsurgeon"))
    }

    @Test
    fun `plugin registers depSurgeonAnalyze task`() {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(DepSurgeonPlugin::class.java)

        assertNotNull(project.tasks.findByName("depSurgeonAnalyze"))
    }

    @Test
    fun `plugin registers depSurgeonReport task`() {
        val project = ProjectBuilder.builder().build()
        project.plugins.apply(DepSurgeonPlugin::class.java)

        assertNotNull(project.tasks.findByName("depSurgeonReport"))
    }
}
