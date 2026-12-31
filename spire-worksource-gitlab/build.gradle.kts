plugins { `java-library` }
java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }
repositories { mavenCentral() }
dependencies {
    api(project(":spire-worksource"))
    implementation(project(":spire-contract"))
    implementation(project(":spire-context-gitlab"))
    implementation(project(":spire-scm-gitlab"))
    implementation(project(":spire-http"))
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    testImplementation(testFixtures(project(":spire-worksource")))
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.wiremock:wiremock:3.13.3")
    testImplementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.23.1")
}
tasks.test { useJUnitPlatform() }
