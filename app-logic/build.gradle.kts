plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kover)
    alias(libs.plugins.detekt)
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core-domain"))
    implementation(project(":core-data"))
    implementation(libs.kotlinx.coroutines.core)

    testFixturesImplementation(project(":core-domain"))
    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":core-data")))
    testImplementation(testFixtures(project(":core-domain")))
    testImplementation(libs.kotlinx.coroutines.test)
}
