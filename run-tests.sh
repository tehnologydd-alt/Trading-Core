#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
jar=$(mktemp --suffix=.jar)
trap 'rm -f "$jar"' EXIT
kotlinc core/src/main/kotlin/core/*.kt core/src/test/kotlin/core/*.kt -include-runtime -d "$jar"
java -cp "$jar" core.CoreTestKt
java -cp "$jar" core.ArchitectureTestKt
java -cp "$jar" core.LiveMarketTestKt
java -cp "$jar" core.ForecastTrackingTestKt

java -cp "$jar" core.FilterPolicyTestKt

java -cp "$jar" core.PaperTradingTestKt

java -cp "$jar" core.RiskTestKt

java -cp "$jar" core.TradingStatsTestKt

java -cp "$jar" core.LeverageTestKt

java -cp "$jar" core.DemoProtocolTestKt

java -cp "$jar" core.FeedClockTestKt

java -cp "$jar" core.PositionValuationTestKt

java -cp "$jar" core.DemoOrderProtocolTestKt

java -cp "$jar" core.StopAnchorTestKt

java -cp "$jar" core.DemoAutoMathTestKt

java -cp "$jar" core.DemoSettlementTestKt

java -cp "$jar" core.TargetObservationTestKt

java -cp "$jar" core.ExchangePositionMathTestKt

java -cp "$jar" core.BookExecutionTestKt

java -cp "$jar" core.LiveCycleTestKt
