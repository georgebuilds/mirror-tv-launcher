plugins {
    jacoco
    kotlin("jvm")
}
kotlin {
    jvmToolchain(21)
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    // JaCoCo 0.8.16 recognizes the exhaustive when bytecode used with Kotlin's 2.4 API.
    // Remove the API pin once JaCoCo 0.8.17 with Kotlin 2.5 filtering is stable.
    compilerOptions.apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_4)
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
dependencies { testImplementation(kotlin("test-junit")) }

jacoco { toolVersion = "0.8.16" }
tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}
tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test)
    violationRules {
        rule {
            for (metric in listOf("LINE", "BRANCH")) {
                limit {
                    counter = metric
                    minimum = BigDecimal("1.0000")
                }
            }
        }
    }
}
tasks.check { dependsOn(tasks.jacocoTestCoverageVerification, tasks.jacocoTestReport) }

// The pages and model the headless Chrome test serves, rendered by the same code as the TV.
tasks.register<JavaExec>("writeEditorFixture") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.georgebuilds.tvhome.core.EditorFixtureKt")
    args(
        layout.buildDirectory.dir("editor-fixture").get().asFile.absolutePath,
        rootProject.file("app/src/main/kotlin/com/georgebuilds/tvhome/pilot/HomePalette.kt").absolutePath,
    )
}
