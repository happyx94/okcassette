plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.maven.publish)
}

description = "JUnit 4 rule for okcassette: pick a tape per test with @Tape."

dependencies {
    api(project(":core"))
    api(libs.junit4)

    testImplementation(libs.mockwebserver)
}

tasks.test {
    useJUnit()
}
