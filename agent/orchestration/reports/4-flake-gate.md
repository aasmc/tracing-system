# Phase 4 — M-test flake gate (2026-12-03)

**Status:** PASS — 10/10 consecutive runs.

- Command per run: `mvn verify -pl tc-ingester -am -Dit.test=OtlpRecordListenerIT,ReplayIT,PostgresOutageIT,MissingPartitionIT,StartupIT,SchedulerIT,SelfTracingIT -Dtest=IdpGoldenRecordsTest,IngesterPropertiesBindingTest -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false`.
- Every run: 12 M integration tests + 4 unit/golden tests, zero failures/errors/skips, `BUILD SUCCESS`.
- Total gate time: about 336 s. Logs retained outside the repository as `/tmp/tcs-phase4-m-tests-1.log` … `/tmp/tcs-phase4-m-tests-10.log`.
- Any subsequent production/test correction invalidates this gate for the final diff and requires a rerun.


## Final reviewed candidate (supersedes earlier runs)

- After all production/test review corrections: **10/10 consecutive runs green** on the final candidate.
- Every run: 14 M integration tests + 6 accepted unit/golden/binding tests, zero failures/errors/skips, `BUILD SUCCESS`.
- Total gate time: 641.5 s. Logs: `/tmp/tcs-phase4-accepted-m-tests-1.log` … `/tmp/tcs-phase4-accepted-m-tests-10.log`.
- Independent final reviewer verdict: **APPROVE** (`4-final-review.md`).
