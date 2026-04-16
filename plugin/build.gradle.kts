plugins {
    `kotlin-dsl`
    `java-gradle-plugin`
    `maven-publish`
    id("com.gradle.plugin-publish") version "1.3.0"
}

group = "io.github.kianshirvani"
version = project.findProperty("version") ?: "0.1.0"

gradlePlugin {
    website.set("https://github.com/KianShirvani/depsurgeon")
    vcsUrl.set("https://github.com/KianShirvani/depsurgeon")

    plugins {
        create("depsurgeon") {
            id = "io.github.kianshirvani.depsurgeon"
            implementationClass = "io.github.kianshirvani.depsurgeon.DepSurgeonPlugin"
            displayName = "DepSurgeon - AI-Assisted Dependency Analysis"
            description = "Gradle plugin that orchestrates dependency analysis, SBOM generation, CVE scanning, and duplicate class detection to identify redundant dependencies in JVM applications. Developed at UBC Okanagan Computer Science."
            tags.set(listOf("dependencies", "security", "analysis", "sbom", "cve", "dependency-management", "static-analysis"))
        }
    }
}

publishing {
    publications {
        withType<MavenPublication> {
            pom {
                name.set("DepSurgeon")
                description.set("AI-assisted dependency consolidation for JVM applications")
                url.set("https://github.com/KianShirvani/depsurgeon")
                licenses {
                    license {
                        name.set("Apache License 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0")
                    }
                }
                developers {
                    developer {
                        id.set("kianshirvani")
                        name.set("Kian Shirvani")
                        organization.set("UBC Okanagan Computer Science")
                        organizationUrl.set("https://cmps.ok.ubc.ca/")
                    }
                    developer {
                        id.set("rlawrenc")
                        name.set("Dr. Ramon Lawrence")
                        organization.set("UBC Okanagan Computer Science")
                        organizationUrl.set("https://cmps.ok.ubc.ca/")
                        roles.set(listOf("Supervisor"))
                    }
                }
                scm {
                    connection.set("scm:git:git://github.com/KianShirvani/depsurgeon.git")
                    developerConnection.set("scm:git:ssh://github.com/KianShirvani/depsurgeon.git")
                    url.set("https://github.com/KianShirvani/depsurgeon")
                }
            }
        }
    }
}

dependencies {
    // Upstream plugins bundled with DepSurgeon for auto-apply
    implementation(libs.plugins.dependency.analysis.map {
        "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version}"
    })
    implementation(libs.plugins.cyclonedx.map {
        "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version}"
    })
    implementation(libs.plugins.owasp.dependencycheck.map {
        "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version}"
    })

    // JSON parsing
    implementation(libs.gson)

    // Testing
    testImplementation(libs.junit.api)
    testRuntimeOnly(libs.junit.engine)
}

tasks.test {
    useJUnitPlatform()
}
