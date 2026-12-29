buildscript {
    configurations.classpath { resolutionStrategy.force("org.apache.commons:commons-lang3:3.21.0") }
}

plugins {
    java
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.mirukusora26"
version = "0.0.1-SNAPSHOT"
description = "학교 급식 서비스"

// GHSA-hjgg-fgrg-v37h 수정 버전이 Spring Boot BOM에 반영될 때까지 사용한다.
extra["tomcat.version"] = "11.0.30"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
    providers.gradleProperty("sbeStarterRepository").orNull?.let { location ->
        exclusiveContent {
            forRepository {
                maven {
                    name = "sbeStarter"
                    url = uri(location)
                }
            }
            filter { includeModule("com.mirukusora26.sbe", "sbe-spring-boot-starter") }
        }
    }
}

dependencies {
    implementation("com.mirukusora26.sbe:sbe-spring-boot-starter:0.3.0")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-security")
    developmentOnly("org.springframework.boot:spring-boot-docker-compose")
    runtimeOnly("org.springdoc:springdoc-openapi-starter-webmvc-api:3.2.1")
    runtimeOnly("org.postgresql:postgresql")
    testImplementation("org.springframework.boot:spring-boot-test")
    testImplementation("org.springframework:spring-test")
    testImplementation("org.junit.jupiter:junit-jupiter-api")
    testImplementation("org.assertj:assertj-core")
    testImplementation("org.hamcrest:hamcrest")
    testImplementation("org.mockito:mockito-core")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
