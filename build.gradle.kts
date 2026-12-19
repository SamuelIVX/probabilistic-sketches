plugins {
    `java-library`
}

group = "dev.samhb.sketches"
version = "0.1.0-SNAPSHOT"
description = "Streaming/probabilistic data structures empirically verified against exact oracles"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

val jmhVersion = "1.37"
val jolVersion = "0.17"

sourceSets {
    create("jmh") {
        compileClasspath += sourceSets.main.get().output
        runtimeClasspath += sourceSets.main.get().output
    }
}

val jmhImplementation = configurations.getByName("jmhImplementation")
jmhImplementation.extendsFrom(configurations.implementation.get())
val jmhAnnotationProcessor = configurations.getByName("jmhAnnotationProcessor")

dependencies {
    jmhImplementation("org.openjdk.jmh:jmh-core:$jmhVersion")
    jmhImplementation("org.openjdk.jol:jol-core:$jolVersion")
    jmhAnnotationProcessor("org.openjdk.jmh:jmh-generator-annprocess:$jmhVersion")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation(sourceSets["jmh"].output)
    testImplementation("org.openjdk.jmh:jmh-core:$jmhVersion")
    testImplementation("org.openjdk.jol:jol-core:$jolVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile> {
    options.encoding = Charsets.UTF_8.name()
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial", "-Werror"))
}

tasks.named<JavaCompile>("compileJmhJava") {
    // JMH's generated benchmark stubs occasionally emit benign compiler lints (e.g., rawtypes/unchecked).
    options.compilerArgs.remove("-Werror")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.named("check") {
    dependsOn(tasks.named("compileJmhJava"))
}

tasks.register<JavaExec>("jmh") {
    group = "benchmark"
    description = "Runs the JMH benchmark suite"
    classpath = sourceSets["jmh"].runtimeClasspath
    mainClass = "org.openjdk.jmh.Main"
}

tasks.register<JavaExec>("memoryProbe") {
    group = "benchmark"
    description = "Measures sketch and exact-baseline retained sizes and writes results/memory.csv"
    classpath = sourceSets["jmh"].runtimeClasspath
    mainClass = "dev.samhb.sketches.bench.MemoryProbe"
    args = listOf(layout.projectDirectory.file("results/memory.csv").asFile.absolutePath)
}
