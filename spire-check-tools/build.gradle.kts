// The catalog of check tools: which tool versions exist, the image that holds each, and the rules for a
// list of tools. Framework-free library.
plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    api(project(":spire-contract")) // ToolBlock and CheckImage, the values an approval binds
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.23.1")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // ToolsJsonTest reads the list that the images are built from. The same property name as spire-arch.
    systemProperty("spire.repoRoot", rootProject.projectDir.absolutePath)
    // Undeclared, a wrong row would pass on a cached result.
    inputs.file(rootProject.layout.projectDirectory.file("deploy/tools/tools.json"))
        .withPropertyName("toolsJson")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
