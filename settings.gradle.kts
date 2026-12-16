rootProject.name = "SLBE"

if (!providers.gradleProperty("sbeStarterRepository").isPresent) {
    val starter = file("../SBackEnd/sbe-spring-boot-starter")
    check(starter.resolve("settings.gradle.kts").isFile) {
        "Set -PsbeStarterRepository to a Maven repository containing the pinned SBE starter."
    }
    includeBuild(starter)
}
