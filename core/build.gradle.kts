plugins { kotlin("jvm") }
kotlin { jvmToolchain(17) }
val coreChecks = listOf("CoreTestKt", "ArchitectureTestKt", "LiveMarketTestKt", "ForecastTrackingTestKt", "FilterPolicyTestKt", "PaperTradingTestKt", "RiskTestKt", "TradingStatsTestKt", "LeverageTestKt", "DemoProtocolTestKt", "FeedClockTestKt", "PositionValuationTestKt", "DemoOrderProtocolTestKt", "StopAnchorTestKt", "DemoAutoMathTestKt", "DemoSettlementTestKt", "TargetObservationTestKt", "ExchangePositionMathTestKt", "BookExecutionTestKt", "LiveCycleTestKt", "ForecastQualityTestKt").map { entry ->
        tasks.register<JavaExec>("verify$entry") {
            dependsOn(tasks.testClasses)
            classpath = sourceSets["test"].runtimeClasspath
            mainClass.set("core.$entry")
        }
}
val verifyCore by tasks.registering { dependsOn(coreChecks) }
