# Report 7-java-review-fix — Java-owner review corrections

**Status:** DONE — both review findings were reproduced red, corrected, and verified green by focused and full-reactor runs.

## Production corrections

- **Atomic second factor per session:** `opentelemetry-demo/idp-service/src/main/java/ru/aasmc/opentelemetrydemo/idp/IdpLoginState.java` now stores a `SessionState` object with its own monitor. `IdpLoginService.secondFactor` obtains that session, synchronizes on its monitor, and re-checks by identity that the session is still current. OTP downstream verification, invalid-OTP result, session consumption, code creation and hashed-code issuance all occur inside that per-session critical section.
  - A second caller for the same session waits and then observes the consumed session, returning `INVALID_SESSION` without another OTP request or code.
  - Unrelated sessions have different monitors; the downstream network call is not serialized globally. Existing state-map synchronization remains limited to short map operations.
  - Invalid OTP does not remove the session, so the existing retry workflow is preserved.
- **Issuing-client binding:** `IdpLoginState.consumeAuthorizationCode(codeHash, clientId)` now looks up the stored code state and removes it only when the stored issuing `clientId` equals the redeeming client. Lookup/check/removal are synchronized and single-use. A mismatch returns no state and leaves the code available for the issuing client.
  - `IdpLoginService.token` retains the existing generic 400 `INVALID_AUTHORIZATION_CODE` response for mismatch. Its rejection audit uses a null user, so no success or user attribution is emitted for the mismatched attempt.
  - Correct-client redemption still emits one `TOKEN_ISSUED` audit and returns the token. Authorization codes remain stored and correlated only by SHA-256.

## Full-context regressions

Added `opentelemetry-demo/idp-service/src/test/java/ru/aasmc/opentelemetrydemo/idp/IdpReviewIT.java` with constructor injection, Russian display names, real IdP context/RestClient calls and WireMock downstream servers:

1. **Barrier-controlled concurrency:** two executor threads wait on the same `CyclicBarrier`, then submit the same session/OTP concurrently. A 200 ms WireMock OTP delay forces overlap in the old implementation. Assertions require exactly one 200 and one 400, one `CODE_ISSUED` and one `INVALID_SESSION`, exactly one OTP downstream call, exactly one usable code, and exactly one successful token audit after correct redemption. Executor and barrier waits are bounded.
2. **Mismatched client:** `other-client` redemption must return 400 without consuming the code, without `TOKEN_ISSUED`, and without attributing `u-42` to that attempt. Subsequent `bookstore-web` redemption of the same code must return 200/`TOKEN_ISSUED` and produce exactly one correctly attributed success event.

Test-only support added delayed OTP stubs and request-body capture to `AccountAuditStubs.java`. `IdpLoginIT.java` was adjusted only to pass the now-required client argument in its existing bounded-state assertions; no assertion was weakened.

## Red-before-fix evidence

Command: `./mvnw clean verify -pl idp-service -Dit.test=IdpReviewIT -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false` against the original implementation produced **2 tests, 2 failures, 0 errors**:

- `concurrentSecondFactorIssuesOnlyOneCode`: actual statuses **[200, 200]**, expected exactly **[200, 400]**. Both callers had independently passed session lookup and issued codes.
- `mismatchedClientDoesNotConsumeCode`: mismatched redemption expected **400** but returned **200** with `TOKEN_ISSUED` for `other-client`.

No production file was changed before this red run.

## Green verification

- The same focused clean command after the production correction executed both regressions successfully: **2/2 tests passed**. Its Maven process then reported a formatting-only Spotless failure for the three updated bounded-state assertion lines in `IdpLoginIT`; there were no test failures. `./mvnw spotless:apply` corrected that wrapping before final verification.
- Final `opentelemetry-demo ./mvnw verify` → **BUILD SUCCESS** for parent, IdP, account and audit:
  - Existing Surefire tests: **3/3 passed**.
  - IdP Failsafe tests: **11/11 passed** — L-01 5, L-04 1, L-05 3, new review regressions 2.
  - Account Failsafe tests: **8/8 passed** — L-02 4, L-04 1, L-05 3.
  - Audit Failsafe tests: **5/5 passed** — L-03 4, L-04 1.
  - **Total: 27/27 tests passed, 0 failures/errors/skips.** Spotless checked all 45 Java files; JaCoCo completed for all three service modules; executable jars were repackaged.
- Existing `IdpLoginIT.invalidOtpKeepsSessionAndHasTypedAttempt` passed in the full run, proving invalid-OTP retry still succeeds. Existing complete-flow/correct-client and replay protections also passed. W3C propagation and timeout/error regressions remain green.

## Scope and handoff

Only the two IdP production files and the three IdP test/fixture files described above were changed for this Java-owner packet. Root verifier/load/README, KB and other agents' deployment/UI work were not edited. No commit or Phase 7-1…7-6 work was performed, and no final live acceptance run is claimed. The corrected IdP image must be rebuilt before any later live evidence run.
