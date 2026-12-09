plugins {
    java
    id("org.springframework.boot") version "4.1.1"
}

group = "tutor"
version = "0.0.1-SNAPSHOT"

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(17))
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:4.1.1"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.security:spring-security-oauth2-jose")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-data-mongodb")
    implementation("io.livekit:livekit-server:0.17.0")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.apache.kafka:kafka-clients")
    testImplementation("io.minio:minio:8.6.0")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter:2.0.5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "skipped", "failed") }
    val runInfrastructureTests = providers.environmentVariable("LESSON_INFRA_TEST")
    inputs.property("runInfrastructureTests", runInfrastructureTests.orElse("false"))
    outputs.upToDateWhen { runInfrastructureTests.orNull != "true" }
}

tasks.bootJar {
    archiveFileName.set("online-lesson-service.jar")
}

tasks.jar {
    enabled = false
}
