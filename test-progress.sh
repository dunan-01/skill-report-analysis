#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
classes=$(mktemp -d "${TMPDIR:-/tmp}/credit-progress-classes.XXXXXX")
trap 'rm -rf "$classes"' EXIT
find src/main/java src/test/java -name '*.java' | sort > "$classes/sources.txt"
javac --release 17 -encoding UTF-8 -cp 'lib/*' -d "$classes" @"$classes/sources.txt"
bash ./copy-resources.sh "$classes"
java -cp "$classes:lib/*" com.credit.FailureFinalizationTest
java -cp "$classes:lib/*" com.credit.EnterpriseWarningTest
java -cp "$classes:lib/*" com.credit.RequiredToolsTest
java -cp "$classes:lib/*" com.credit.ModelContextTest
java -cp "$classes:lib/*" com.credit.EvidenceGuardTest
java -cp "$classes:lib/*" com.credit.RecoveryTest
java -cp "$classes:lib/*" com.credit.StepEvidenceFeedbackTest
java -cp "$classes:lib/*" com.credit.StepDataToolsTest
java -cp "$classes:lib/*" com.credit.StepToolSdkTest
java -cp "$classes:lib/*" com.credit.SkillResourcesTest
java -cp "$classes:lib/*" com.credit.SharedInterfacesTest
java -cp "$classes:lib/*" com.credit.Sheet2ContractsTest
java -cp "$classes:lib/*" com.credit.RealDataProviderTest
java -cp "$classes:lib/*" com.credit.AuditInputRefsTest
java -cp "$classes:lib/*" com.credit.EnabledWorkflowTest
java -cp "$classes:lib/*" com.credit.PdfExportTest
java -cp "$classes:lib/*" com.credit.CreditIntegrationTest
java -cp "$classes:lib/*" com.credit.LibraryStoreTest
java -cp "$classes:lib/*" com.credit.QaMarkdownTest
java -cp "$classes:lib/*" com.credit.QaRelevanceTest
java -cp "$classes:lib/*" com.credit.InvestigationQaTest
java -cp "$classes:lib/*" com.credit.RedlineReviewTest
java -cp "$classes:lib/*" com.credit.LogicParityRegressionTest
java -cp "$classes:lib/*" com.credit.FinancialDisclaimerTest
java -cp "$classes:lib/*" com.credit.FinancialReportRegressionTest
java -cp "$classes:lib/*" com.credit.FinancialMetricAliasTest
java -cp "$classes:lib/*" com.credit.ProgressDisplayTest | tee "$classes/result.txt"
fixtures=$(sed -n 's/.*fixtures: //p' "$classes/result.txt")
node src/test/js/progress-display.test.js "$fixtures"

node src/test/js/workbench-loading.test.js
node src/test/js/async-execution.test.js
node src/test/js/completion-dialog.test.js
node src/test/js/project-library.test.js
