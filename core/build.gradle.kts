plugins { kotlin("jvm") }
kotlin { jvmToolchain(17) }
val verifyCore by tasks.registering {
    dependsOn(listOf("CoreTestKt", "ArchitectureTestKt", "LiveMarketTestKt", "ForecastTrackingTestKt", "FilterPolicyTestKt", "PaperTradingTestKt").map { entry ->
        tasks.register<JavaExec>("verify$entry") {
            dependsOn(tasks.testClasses)
            classpath = sourceSets["test"].runtimeClasspath
            mainClass.set("core.$entry")
        }
    })
}
