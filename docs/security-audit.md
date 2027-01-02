# ForgetOps security audit (Day S, 23 Dec 2026)

Audit of the whole codebase against the 30 categories of "The Ultimate Vibe Coding Security Audit Guide",
run the way its master prompt describes: architecture and trust boundaries, detection with evidence,
remediation plan, fixes, security regression tests, final report. Line numbers refer to the code after the
fixes; "before" describes the Day 10 code.

Status values: **Fixed**, **Pending**, **Not Applicable**, **Unverified** (the doc's four), plus
**No issue found** for a check that applies, was examined, and needed no change.

## 1. Architecture and trust boundaries

```
 back-office people / services            the protected company ("Dukaan Express")
   (operator, DPO, legal, admin)             (its service account)
              │  X-API-Key                               │  X-API-Key
              ▼                                          ▼
 ┌────────────────────────── ForgetOps (Spring Boot, 127.0.0.1:8085) ───────────────────────────┐
 │ size limit → API key → rate limit → role rules (deny by default) → controllers → services    │
 │ LLM (Ollama): reads requests, judges look-alikes, classifies tables. Never acts on its own:  │
 │ guardrails + a human-approved plan decide.                                                   │
 └───────┬──────────────┬──────────────┬───────────────┬────────────────────────────────────────┘
         ▼              ▼              ▼               ▼
     Postgres        OpenBao        Qdrant         Temporal          (all 127.0.0.1 only)
  (records encrypted (one key per  (vectors)     (saga history:
   per person)        person)                     ids and counts only)
```

Boundaries that matter:
1. **Callers → API.** Nobody on the internet should reach it; callers are services and a few staff.
2. **Request text → LLM.** Request text, chat messages and table samples are untrusted data that reach a model.
3. **API → its own infrastructure.** Postgres, OpenBao, Qdrant, Temporal must only be reachable by the app.
4. **Dev → prod.** Development shortcuts (dev tokens, in-memory vault, chaos switch) must never reach production.

## 2. Summary

| No. | Category | Severity (before) | Status |
|----|----------|-------------------|--------|
| 1 | Broken Access Control | **Critical** | Fixed |
| 2 | IDOR / BOLA | Medium | Fixed (role scoping); Pending (per-person access, Day 15) |
| 3 | Exposed API Keys | Medium | Fixed |
| 4 | Price Manipulation | n/a | Not Applicable |
| 5 | Negative Quantity Exploit | Low | No issue found (hardened) |
| 6 | Fake Payment | n/a | Not Applicable |
| 7 | Coupon & Reward Abuse | n/a | Not Applicable |
| 8 | Privilege Escalation | **Critical** | Fixed |
| 9 | Authentication & OTP Bypass | High | Fixed (API keys); OTP Not Applicable |
| 10 | Prompt Injection | Medium | Fixed (ForgetOps); Pending (demo company's RAG, by design) |
| 11 | Cross-Site Scripting | Low | Not Applicable (no UI yet); headers added |
| 12 | Malicious File Upload | Low | Fixed (no uploads; symlinks) |
| 13 | Environment Variable Exposure | Medium | Fixed |
| 14 | SQL / NoSQL Injection | Low | Fixed (defence in depth) |
| 15 | JWT Vulnerabilities | n/a | Not Applicable |
| 16 | Rate Limit Bypass & DoS | High | Fixed (per instance); Pending (shared limit for several instances) |
| 17 | Row-Level Security Bypass | Low | Not Applicable (single tenant); Pending (read-only DB role) |
| 18 | Predictable Security Tokens | n/a | No issue found |
| 19 | Cross-Site Request Forgery | n/a | No issue found (stateless, no cookies) |
| 20 | CORS Misconfiguration | n/a | No issue found (closed, tested) |
| 21 | Server-Side Request Forgery | n/a | No issue found |
| 22 | Insecure Session Management | n/a | Not Applicable (stateless, tested) |
| 23 | OAuth / SSO Vulnerabilities | n/a | Not Applicable |
| 24 | Prototype Pollution | n/a | Not Applicable (Java); Java equivalents checked |
| 25 | Regular Expression DoS | Low | Fixed (input limits) |
| 26 | WebSocket Hijacking | n/a | Not Applicable |
| 27 | Server-Side Template Injection | n/a | Not Applicable |
| 28 | Dependency Vulnerabilities | Medium | Fixed (pinning, Dependabot); Unverified (no scan run yet) |
| 29 | Mass Assignment | Low | No issue found (identity part: see 8) |
| 30 | Security Misconfiguration | **High** | Fixed; Pending (TLS, OpenBao dev mode) |

## 3. Findings in detail

### 1. Broken Access Control
| Field | |
|---|---|
| Vulnerability | No authentication or authorization on any endpoint |
| Severity | Critical |
| Affected File | Before: every `*Controller.java` (41 routes), no security dependency in `pom.xml`. After: `security/SecurityConfig.java:89-132` |
| Description | Anyone who could reach port 8085 could register people, read decrypted personal records, shred keys, approve erasures and release legal holds. |
| Evidence | Day 10 `pom.xml` had no Spring Security; `grep -r PreAuthorize\|SecurityFilterChain src` returned nothing; `curl /api/v1/subjects` answered 200 without credentials. |
| Impact | Full read and destroy access to everyone's data, including making erasures happen without approval. |
| Recommended Fix | Server-side authentication per caller and role-based authorization, deny by default. |
| Fix | Spring Security 7.1.1. Per-caller API keys in `X-API-Key`; only their SHA-256 is configured (`FORGETOPS_API_KEYS`, `ApiKeyRegistry.java:71`). Roles OPERATOR, APPROVER, LEGAL, COMPANY, ADMIN, assigned in config. Every route is listed with its roles; anything not listed is `denyAll()` (`SecurityConfig.java:132`), including actuator internals. Health stays open and shows only UP/DOWN. |
| Test Result | `AccessControlTest`: all 38 routes refuse a missing key (401); a 38 routes × 5 callers matrix gets exactly the expected 200/403; unlisted routes 403 even for the admin; path tricks (`..`, `%2e%2e`, `;`, trailing slash, upper case) never reach a protected route. `security-verify.command` step 7 repeats this against the running app. |
| Status | Fixed |

### 2. IDOR / BOLA
| Field | |
|---|---|
| Vulnerability | Object identifiers in paths with no access scoping |
| Severity | Medium |
| Affected File | `SecurityConfig.java:95-128`; `subject/SubjectController.java` (records), `counsel/CounselController.java` (holds) |
| Description | ForgetOps is a back office: an operator legitimately acts on *any* person, so ownership is not per caller. The real object-level risk was that every caller could read every object type, e.g. the company's service account reading decrypted personal records or releasing holds. |
| Evidence | Before: `GET /api/v1/subjects/{id}/records` returned plaintext to anyone. |
| Impact | Cross-role data access (the protected company reading what only privacy operations should). |
| Recommended Fix | Object-level authorization by role; per-person access when people use the API themselves. |
| Fix | Decrypted records, raw records and LLM look-alike searches: OPERATOR only. Holds: LEGAL. Approvals: APPROVER. The company account reaches only its own API and the registration endpoints. |
| Test Result | `AccessControlTest.everyRoleReachesExactlyItsOwnRoutes`; verify step 7 ("The company can't read decrypted records" 403). |
| Status | Fixed. **Pending:** when people check their own receipts (Day 15), each will need a token scoped to their own subject id. |

### 3. Exposed API Keys
| Field | |
|---|---|
| Vulnerability | Secrets in configuration |
| Severity | Medium |
| Affected File | `application.yml:21,51,66`; `docker-compose.yml:37` |
| Description | There is no frontend bundle, and no secret is hardcoded in Java. But the dev OpenBao root token, the dev DB password and the dev suppression pepper are config defaults, with nothing stopping production from using them. |
| Evidence | `openbao-token: ${OPENBAO_TOKEN:forgetops-dev-root}`; `password: forgetops`; `suppression-pepper: ${...:dev-only-...}`. |
| Impact | A production deploy that forgets one environment variable would run with a publicly known secret. |
| Recommended Fix | Keep secrets out of code; refuse dev secrets in production; never configure raw API keys. |
| Fix | `ProductionSafetyCheck` (`security/ProductionSafetyCheck.java:49`), run on the first startup event (`ForgetOpsApplication.java:19`): with the prod profile the app refuses to start on any dev token, password or pepper, an empty key list, the in-memory vault, or the chaos switch. It lists every problem and never prints a value. `application-prod.yml` has no defaults for secrets. API keys are configured only as SHA-256 hashes; a raw key in the config is rejected (`ApiKeyRegistry.java:71`). |
| Test Result | `SecurityPartsTest.theProdProfileRefusesEveryDevShortcutAndNamesNoValues`, `aMistakeInTheKeyConfigStopsTheAppWithoutPrintingAnySecret`. Run live in the workspace: exit 1, five problems listed, no secret value in the log, no database migration attempted. Verify step 12 repeats it on the Mac. |
| Status | Fixed. **Rotation:** the dev values are public by design and were never real secrets; nothing needs rotating. |

### 5. Negative Quantity Exploit
| Field | |
|---|---|
| Vulnerability | Negative or absurd amounts |
| Severity | Low |
| Affected File | `company/CompanyController.java:72`, `company/BillingService.java:31`, `V7__counsel.sql:10` |
| Description | The only amount is an invoice total in paise. |
| Evidence | Already checked three times on Day 10 (API `@Positive`, service, DB `check (amount_paise > 0)`). |
| Fix | Added an upper bound (`@Max`) and length limits on every invoice field. |
| Test Result | Live: `-5` → 400 "amountPaise must be greater than 0"; `Sql10` check: a 0 amount is refused by the database. |
| Status | No issue found (hardened) |

### 8. Privilege Escalation
| Field | |
|---|---|
| Vulnerability | Spoofable identity; four-eyes bypass; break-glass tools open to all |
| Severity | Critical |
| Affected File | Before: `saga/ErasureRequestController.java:41-45` (`requestedBy`, `by` from the body), `counsel/CounselController.java` (`placedBy`, `by`). After: `security/Caller.java:24`, `ErasureRequestController.java:57,75`, `CounselController.java:77` |
| Description | Who requested, approved, placed or released was a name typed into the request. Anyone could approve "as dpo-meera", so four-eyes protected nothing. `POST /subjects/{id}/shred` (destroy a key immediately, no plan, no approval) was open to everyone. |
| Evidence | `{"by":"dpo-meera"}` was accepted from any caller; the only check compared two client-supplied strings. |
| Impact | One person could erase anyone with no second person involved, or shred keys outright. |
| Recommended Fix | Roles assigned server-side only; identity from authentication; privileged actions restricted. |
| Fix | The caller's name comes from its API key. The old body fields are optional; if sent, they must name the caller, otherwise 403 (`Caller.resolve`). Four-eyes compares authenticated callers (`ErasureService.java:91`). Only APPROVER may approve; a caller with both roles still can't approve their own request. Direct shred, direct vector erase and forensics are ADMIN only. Roles can't be set through any API. |
| Test Result | `AccessControlTest.theApproverIsWhoeverTheKeyBelongsToNotWhatTheBodySays`; verify step 8: claiming to be Meera → 403, operator-only approving → 403, approving one's own request → 409, Meera approving "as Ravi" → 403, Meera's approval recorded as Meera. |
| Status | Fixed |

### 9. Authentication & OTP Bypass
| Field | |
|---|---|
| Vulnerability | Brute force and timing on API keys |
| Severity | High (once keys exist) |
| Affected File | `security/ApiKeyRegistry.java:87-94`, `security/ApiKeyAuthenticationFilter.java:55` |
| Description | There are no logins or OTPs. Keys are 256-bit random values (`openssl rand -hex 32`), so guessing is infeasible; the risks are timing leaks and floods of guesses. |
| Fix | Every configured hash is compared, in constant time (`MessageDigest.isEqual`). Keys shorter than 32 characters are rejected before any comparison. Wrong keys are limited to 10 per minute per address (429 after that). **A valid key is never locked out**: attacking the running app showed that an address-wide lockout would let one attacker behind a shared NAT or proxy lock out every real caller, so only wrong keys are slowed down. |
| Test Result | `AccessControlTest.wrongKeysAreRefusedAndTooManyFromOneAddressAreBlocked`, `SecurityPartsTest.onlyTheHashIsConfiguredAndTheKeyFindsItsCaller`; live: 10 × 401, then 429, real key 200. |
| Status | Fixed. OTP / 2FA: Not Applicable (no human logins; OIDC with MFA is the upgrade path). |

### 10. Prompt Injection
| Field | |
|---|---|
| Vulnerability | Untrusted text reaching LLMs |
| Severity | Medium |
| Affected File | `counsel/RequestInterpreter.java:38,41,105`; `cartographer/Classifier.java:28`; `tracer/ParaphraseJudge.java:30,153`; `company/SupportAgent.java:47,121` |
| Description | Four places send untrusted text to a model: the request interpreter, the Tracer's judge, the Cartographer's classifier, and the demo company's support bot (RAG). |
| Evidence and controls | No model has tools or can act on its own. Every output is schema-constrained JSON, checked by code. **Interpreter:** fixed vocabulary, quote must be in the request, instruction-like text flagged, NEEDS_HUMAN on doubt, and a human approves every plan. **Judge:** every quoted phrase must exist in the copy and carry one of her anchors (a judge "blaming Anjali" without her details is overruled). **Classifier:** regex findings can only add to the model's verdict, never be removed by it. |
| Remaining | **Demo company:** its RAG retrieves other customers' messages into the prompt, and on Day 9 the bot gave Anjali Priya's phone number. That's a real LLM data-leak pattern (sensitive information disclosure). It is kept on purpose, because spreading data is what ForgetOps exists to clean up. A real shop should retrieve only the asking customer's own history. A table whose only personal data is names (no phones or e-mails) could be talked out of by an injected sample row. |
| Test Result | `RequestInterpreterTest` (7, incl. `anInjectedInstructionIsFlaggedEvenWhenTheModelFallsForIt`), `TracerTest.aJudgeThatBlamesAnjaliWithoutAnyDetailOfPriyaIsOverruled`, `ClassifierTest`; Day 10 verify: the injected request goes to a human. |
| Status | Fixed (ForgetOps). Pending (demo company RAG scoping: by design). |

### 11. Cross-Site Scripting
| Field | |
|---|---|
| Vulnerability | Untrusted content rendered in a browser |
| Severity | Low |
| Affected File | `security/SecurityConfig.java:75-79`; `lineage/LineageController.java` (Mermaid as text/plain) |
| Description | There is no HTML front end yet; the API returns JSON and one text/plain Mermaid map that includes locators. |
| Fix | Every response carries `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'`, `X-Content-Type-Options: nosniff` and `X-Frame-Options: DENY`, so a response can't run as a page. |
| Test Result | `AccessControlTest.everyResponseCarriesStrictHeadersAndNoSessionCookie`; verify step 11. |
| Status | Not Applicable (no UI). The verifier page (Day 15) and demo UI (Day 24) need output encoding and their own CSP. |

### 12. Malicious File Upload
| Field | |
|---|---|
| Vulnerability | Reading files the caller shouldn't control |
| Severity | Low |
| Affected File | `forensics/GhostScanner.java:32,59,72`; `cartographer/CompanyDataSources.java:164` |
| Description | No endpoint accepts uploads. Two features read server folders: the forensic scanner (folder name from the request) and the Cartographer (the company's data folder). Both already refused names outside their folder. But a symlink planted inside would have been followed, and one error message revealed the server's absolute path. |
| Fix | Symlinks are no longer followed (`LinkOption.NOFOLLOW_LINKS`); the error no longer includes a path; the forensic endpoint is ADMIN only; the name pattern is `[a-z0-9][a-z0-9-]{0,40}`. |
| Test Result | `GhostScannerTest.aSymlinkInTheEvidenceFolderIsNotFollowed` (a link to a "secret" file is not read; no path in the error), `refusesToReadOutsideTheEvidenceFolder`. |
| Status | Fixed |

### 13. Environment Variable Exposure
| Field | |
|---|---|
| Vulnerability | Secrets in logs, git or responses |
| Severity | Medium |
| Affected File | `ForgetOpsApplication.java:13`; `.gitignore`; `company/CompanyController.java:106`; `ai/TraceLog.java:228` |
| Description | Adding Spring Security made Boot print a generated password at every start (caught on the first boot). `/company/state` returned the trace file's absolute path. Prompt logs (personal data by nature) were created world-readable. |
| Fix | The default user is excluded (no generated password). API keys are only ever hashes, and the verify script creates fresh random keys per run that never touch disk. The response gives only the file name. Prompt logs are created `rw-------`. `.env`, `data/`, `logs/` are git-ignored. |
| Test Result | `TraceLogTest.theLogFileIsReadableByItsOwnerOnly`; verify step 12: no key in any log, no generated password, no `.env` ever committed, the prompt log is `-rw-------`. |
| Status | Fixed. When the repo is on GitHub, turn on secret scanning with push protection (free for public repositories). |

### 14. SQL / NoSQL Injection
| Field | |
|---|---|
| Vulnerability | SQL built from strings |
| Severity | Low |
| Affected File | `cartographer/CompanyDataSources.java:139`; `company/CompanyRepository.java:328` |
| Description | All queries use bound parameters, except two identifiers that can't be parameters: the Cartographer's table name (from Postgres' own catalog, quoted) and a count over a fixed internal list. Arrays are passed as bound literals with tested escaping. Qdrant filters are built as maps, not strings. |
| Fix | Defence in depth: the Cartographer reads a table only if the catalog lists it at that moment and it's not one of ForgetOps' own tables (an allowlist). |
| Test Result | Against real Postgres 16: system tables, ForgetOps' own tables, `x"; drop table company_invoice; --` and `information_schema.tables` are all refused; the table survives. Day 9 `SqlCheck`: quotes, commas and backslashes round-trip in array literals. |
| Status | Fixed (defence in depth) |

### 16. Rate Limit Bypass & DoS
| Field | |
|---|---|
| Vulnerability | Unlimited requests and unbounded input |
| Severity | High |
| Affected File | `security/RateLimitFilter.java:23`, `security/RateLimiter.java:15`, `security/RequestSizeFilter.java:38`; `@Size` on every request record; `application.yml:7-11` |
| Description | LLM calls take seconds each, and there was no limit on calls or on input size. One field had `@Size`; a multi-MB chat message would have gone to the model and through every regex. |
| Fix | Per-caller budgets (30 model calls and 600 other calls a minute by default), 429 with `Retry-After`. Bodies above 64 KB → 413, including chunked bodies with no declared length. Length limits on every text field and list. Tomcat connection timeout 20 s. Limiter memory is bounded (reset per minute, at most 10,000 keys). |
| Test Result | `AccessControlTest.modelCallsHaveTheirOwnSmallBudget`, `aBodyAboveTheLimitIsRefusedBeforeAnyoneReadsIt`; `SecurityPartsTest.anOversizedBodyWithoutADeclaredLengthIsCutOffWhileReading`, `countsResetEveryMinuteAndMemoryStaysBounded`. Live: the 31st model call → 429; 70 KB → 413; 4,001 characters → 400 naming the field. |
| Status | Fixed (per instance). **Pending:** with several instances, the limit needs a shared store (Redis), and the reverse proxy must be the trusted source of client addresses (`server.forward-headers-strategy=native` in prod). |

### 17. Row-Level Security Bypass
| Status | Not Applicable as RLS: one tenant, and no end-user queries. **Pending (least privilege):** the app connects as the schema owner, and the Cartographer's discovery should use a separate read-only role (cloud setup, Days 20-21). |
|---|---|

### 25. Regular Expression DoS
| Field | |
|---|---|
| Affected File | `surgeon/NeedleFinder.java:46-47`, `counsel/RequestInterpreter.java:41`, `tracer/*.java`, `vector/QdrantVectorStore.java:38` |
| Description | All patterns were reviewed. None has nested ambiguous quantifiers. The e-mail pattern's `find()` is quadratic on a long run of word characters with no `@`, which only matters for very large inputs. |
| Fix | Input caps (4,000 characters for messages and requests, 64 KB bodies) bound every regex's input. |
| Status | Fixed (input limits) |

### 28. Dependency Vulnerabilities
| Field | |
|---|---|
| Affected File | `docker-compose.yml:36,45,56`; `.github/dependabot.yml`; `pom.xml` |
| Description | Three images were on `:latest` (OpenBao, Qdrant, Temporal), so every run could silently pull a different, or compromised, image. Java dependencies are managed by Spring Boot 4.1.1 (current), Temporal 1.42.0, SnakeYAML 2.6. |
| Fix | Images pinned (OpenBao 2.7.4, Qdrant v1.20.4, Temporal 1.10.0; Postgres 17). Dependabot weekly for Maven, Docker Compose and GitHub Actions. Spring Security 7.1.1 came from the local Maven cache, version-managed by Boot. |
| Test Result | Verify step 6: no `:latest` image. |
| Status | Fixed (pinning, update automation). **Unverified:** no vulnerability scan has run. The build environment can't reach a vulnerability database. Dependabot alerts start once the repository is on GitHub; `./mvnw org.owasp:dependency-check-maven:check` works on the Mac. |

### 30. Security Misconfiguration
| Field | |
|---|---|
| Vulnerability | Services and the app listening on every network interface |
| Severity | High |
| Affected File | `docker-compose.yml:23-60`; `application.yml:7-11,32`; `application-prod.yml` |
| Description | Ports published as `"5435:5432"` listen on all interfaces. On café or hostel Wi-Fi, anyone nearby could reach Postgres, Qdrant, Temporal's UI and OpenBao, whose dev root token is public, and so read or destroy every key. The app itself also listened on all interfaces with no authentication. |
| Fix | Every port is published on `127.0.0.1`. The app binds `127.0.0.1` in dev; containers (prod profile) bind `0.0.0.0` behind an ingress. Error responses never include messages from the framework, stack traces or bindings. Health shows no details. Only health and info are exposed. Security headers on every response. The prod guard (item 3). |
| Test Result | Verify step 6: the app and all four services answer only on 127.0.0.1, and nothing answers on the Mac's Wi-Fi address. Live in the workspace: bound to 127.0.0.1. |
| Status | Fixed. **Pending:** TLS is terminated at the ingress (Days 21-22); OpenBao still runs in dev mode (persistent, sealed OpenBao on Day 20). |

### Items that don't apply, or needed no change

| No. | Category | Why |
|---|---|---|
| 4 | Price Manipulation | No checkout or pricing. The demo company's invoice endpoint records an invoice from the shop's own service account (COMPANY role); a customer never sends a price. |
| 6 | Fake Payment | No payments. |
| 7 | Coupon & Reward Abuse | No coupons or rewards. |
| 15 | JWT | No JWTs: opaque API keys. If OIDC is added, verify signature, `iss`, `aud`, `exp` with an algorithm allowlist. |
| 18 | Predictable Tokens | Every id is a random UUIDv4 (`UUID.randomUUID`, SecureRandom); no `Random` or `Math.random` in main code; keys come from `openssl rand -hex 32`; the suppression list uses HMAC-SHA256 with a secret pepper. |
| 19 | CSRF | Credentials travel in a custom header, never in cookies, and the app is stateless, so a browser on another site has no ambient credential to send. CSRF protection is off on purpose (`SecurityConfig.java:68`), and tests prove no cookie or session is ever created. No GET endpoint changes state. |
| 20 | CORS | No CORS configuration: no `Access-Control-Allow-Origin` is ever sent (tested with an `evil.example` preflight and request). |
| 21 | SSRF | No endpoint takes a URL. Outbound targets (Ollama, Qdrant, OpenBao, Temporal) come only from configuration. |
| 22 | Sessions | `SessionCreationPolicy.STATELESS`; no session, no cookie (tested). |
| 23 | OAuth / SSO | None yet. For people (not services), OIDC with PKCE via Keycloak is the upgrade path. |
| 24 | Prototype Pollution | JavaScript-only. Java's equivalents were checked: Jackson default typing is never enabled, and the policy YAML uses SnakeYAML's `SafeConstructor` (`PolicyLoader.java:55`) and rejects unknown keys. |
| 26 | WebSocket | None. |
| 27 | SSTI | No template engine. Prompts are built with `String.formatted`; their risk is prompt injection (item 10). |
| 29 | Mass Assignment | Every request body is a record with explicit fields. No endpoint binds to a database row. Passport status or kind, roles and erasure states can't be set through the API. The identity fields were the one real case (item 8). |

## 4. Modified and new files

- New: `security/` (`SecurityConfig`, `ApiKeyRegistry`, `ApiKeyAuthenticationFilter`, `RateLimitFilter`, `RateLimiter`, `RequestSizeFilter`, `Problems`, `Caller`, `Role`, `SecurityProperties`, `ProductionSafetyCheck`), `application-prod.yml`, `.github/dependabot.yml`, `scripts/security-verify.command`, this report.
- Changed: `ForgetOpsApplication`, `ErasureRequestController`, `CounselController`, `ApiExceptionHandler`, request records (`CompanyController`, `ForensicsController`, `ErasureController`, `GoldenModel`, `SubjectViews`, `LineageViews`), `CompanyDataSources`, `GhostScanner`, `TraceLog`, `application.yml`, `docker-compose.yml`, `pom.xml`, `scripts/_common.sh`, `scripts/day01-verify.command`, `scripts/day02/03/06-verify.command` (raw curl → authenticated helper).

## 5. Test results

- Unit tests: 152 → **173**, all passing in the workspace (AccessControlTest 11, SecurityPartsTest 8, GhostScannerTest +1, TraceLogTest +1).
- **Verified on the Mac (24 Dec 2026, commit ccefba5)**: security-verify passed all 75 checks, including the ones that only a real machine can show (nothing answers on the Wi-Fi address, the prod profile refusing to start with exit 1 and five problems, the prompt log at -rw-------).
- Live in the workspace against the running app, on real Postgres and Qdrant: 401 without a key or with a wrong one; 403 for wrong roles, impersonation and unlisted routes; 409 for approving one's own request; 413 for 70 KB; 400 without echo; wrong-key lockout after 10 with real keys unaffected; the 31st model call → 429; all headers present; no CORS; bound to 127.0.0.1; prod guard refusing with five problems and no values.
- On the Mac: `scripts/security-verify.command` (12 steps). _Result recorded in WORKLOG when run._

## 6. Pre-deployment checklist

| Item | State |
|---|---|
| All API endpoints have appropriate authorization | ✅ deny by default, role table tested |
| Resource ownership is validated | ✅ by role; ⏳ per-person tokens for Day 15 |
| No confidential API keys are exposed | ✅ hashes only; dev secrets refused in prod |
| Prices and payments are verified server-side | n/a |
| Authentication and OTP systems are secured | ✅ API keys (constant time, limited); OTP n/a |
| User inputs are validated on the backend | ✅ every field, body size |
| Database queries are protected against injection | ✅ |
| File uploads are securely handled | n/a (no uploads); folder reads hardened |
| JWT and session security is implemented | n/a (no JWT, stateless) |
| Rate limiting and resource protection are enabled | ✅ per instance; ⏳ shared limit when scaled out |
| Database access policies are verified | ⏳ read-only role for discovery (Days 20-21) |
| AI tools have restricted permissions | ✅ no tools; guardrails; human approval |
| Dependencies are scanned for vulnerabilities | ⏳ Dependabot configured, first scan when pushed |
| Production configurations are hardened | ✅ guard, headers, localhost binding; ⏳ TLS, persistent OpenBao |
| Security regression tests have passed | ✅ workspace; Mac run pending |

## 7. Remaining risks and deployment recommendations

1. **TLS.** API keys travel in a header; outside localhost, only behind HTTPS (ingress on Days 21-22).
2. **OpenBao dev mode** loses all keys on restart and uses a root token. Day 20: persistent storage, auto-unseal, a token scoped to the Transit engine.
3. **API keys for people.** Keys are right for services. For staff, use OIDC (Keycloak) with MFA, mapping groups to the same roles.
4. **Key rotation.** Add a second hash for a caller, roll the client over, remove the old one. Two hashes per caller aren't supported yet.
5. **Several instances.** Move rate limits to a shared store, and set the proxy as the only trusted source of client addresses.
6. **Least-privilege database roles** for the app and for discovery.
7. **Demo company RAG** shares other customers' messages with the model (item 10): by design here, never in a real shop.

The doc's own caveat applies: completing this checklist does not guarantee complete security. Every fix
above was tested, but only what is listed as tested has been.

## 8. Day 11 addendum: the MCP endpoint and Counsel's answers

Day 11 added a new way in, `POST /mcp`, and a new model call, `POST /api/v1/counsel/ask`. Each was
checked against the items above before it was committed.

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 1, 8 Access control, privilege | An AI agent uses its key on the REST API (start, approve, shred) | New role AGENT: `/mcp` only; every REST route still denies it | AccessControlTest matrix (AGENT row), day11-verify step 11 |
| 1 | An agent changes something through a tool | All six tools are read-only (and say so in annotations); erasures stay with people and four eyes | McpServerTest `sixToolsEveryOneReadOnly...` |
| 9 Credentials | MCP clients send `Authorization: Bearer`, not `X-API-Key` | Same key registry, same hashes, same wrong-key limit; other schemes are not keys | AccessControlTest `mcpClientsMaySendTheKeyAsABearerToken...` |
| 19, 20 CSRF, CORS | A web page the user visits reaches the local server (DNS rebinding, as the MCP spec warns) | Origin allowlist, empty by default (403); JSON only (415, so a plain form post can't reach it); header credentials | McpServerTest `theEndpointRefusesForeignOrigins...`, `onlyJsonIsAccepted` |
| 13 Data exposure | Tool results carry her phone, messages or locators | Results hold stores, counts, purposes, decisions, rule ids, dates only | McpServerTest `whereIsPriyasDataInTwoToolCalls`, day11-verify step 8 |
| 10 LLM | Her details reach the model through Counsel | The model gets Counsel's decisions only, never values or her reference | CounselAdvisorTest `aGroundedAnswerAboutHerInvoicePasses` |
| 10 | Prompt injection in a question; invented quotes or dates in an answer | Injected-looking questions, unknown citations, quotes that aren't word-for-word, unknown dates → NEEDS_HUMAN | CounselAdvisorTest (4 tests), day11-verify step 7 |
| 16 Rate and size limits | An agent loops on `ask_counsel` and burns the model | `ask_counsel` and `/counsel/ask` spend the caller's model-call budget; 64 KB body limit applies to `/mcp` | McpServerTest `askCounsel...Budget`, AccessControlTest budget test |
| 14 Error handling | A model outage answers 500 with a stack, or names internal hosts | 503 + Retry-After with a fixed message; through MCP, a readable tool error | ApiExceptionHandlerTest |
| 17 Logging | Keys in logs; no record of what an agent asked | Every MCP call is logged with the caller and tool, never the key | day11-verify step 12 |
| 5 Input validation | Malformed JSON-RPC, headers that disagree with the body (a gateway and the server would act on different tools) | Parse, shape and id checks; `Mcp-Method` / `Mcp-Name` / `MCP-Protocol-Version` must match the body (-32020) | McpServerTest (headers, versions, broken messages) |

Remaining: the agent's key works for any person's data (one shop, one data team). A deployment serving
several companies needs a tenant in the key and in every query; it is not built.

## 9. Day 12 addendum: the Adversary

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 1 Access control | Anyone runs attacks (many model calls) or reads what was found | `POST .../attacks` operators only; reports readable by operators, approvers, Legal, admins; agents through the read-only MCP tool | AccessControlTest rows, day12-verify step 7 |
| 16 Rate limits | A baseline loop keeps the model busy | `POST .../attacks` spends the caller's model-call budget | RateLimitFilter EXPENSIVE |
| 13 Data exposure | The report itself becomes a copy of her | Kinds, stores, masked fixed questions, SHA-256 of answers; the attacker model's own questions are not kept (they can repeat what a leak said, beyond her needles: found on the Mac) | AdversaryTest `theReportNeverHoldsHerDetails`, `theAttackersOwnQuestionsAreNeverKept...`, day12-verify steps 7 and 10 |
| 13 | The attack creates new copies of what it finds | Side-effect-free surfaces: no rows, logs, cache, vectors, memory, passports, subjects | day12-verify step 11 |
| 13 | The kit and the leads outlive the erasure | Encrypted under her key, a passport each; NEUTRALIZED by SHRED_KEY | AdversaryTest kit/leads tests, day12-verify step 10 |
| 8 Privilege, four eyes | The requester approves the repair of their own erasure | Retry after a leak refused for the requester (409, and the workflow ignores the signal) | ErasureWorkflowTest, day12-verify step 9 |
| 30 Prod config | The lying-eraser chaos switch reaches production | The prod guard refuses to start with `FORGETOPS_CHAOS_LYING_ERASER` | SecurityPartsTest |
| 10 LLM | A prompt injection in an attacker move reaches the target | That is the point: injections are probes. The target writes nothing, and the attacker never sees more than the target says | AdversaryTest |

## 10. Day 13 addendum: Forget Score and membership inference

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 1 Access control | Anyone reads certificates | Operators, approvers, Legal, admins only; the company gets 403 | AccessControlTest row, day13-verify step 10 |
| 13 Data exposure | The certificate or the scores become a copy of her | Ids, counts, store names and similarity scores only; never a message or a twin | ForgetScoreTest `theCertificateIsCanonical...`, day13-verify steps 7 and 10 |
| 13 | A vector of hers survives with its text blanked | Membership test in every attack round; blocks the shred | MembershipInferenceTest, day13-verify step 8 |
| 17 Integrity | A certificate is changed after the fact | SHA-256 over the exact stored bytes. That alone does not stop someone who can rewrite both; signing and the transparency log are Day 14 | day13-verify step 10 |
| 30 Prod config | The ghost-vector chaos switch reaches production | The prod guard refuses to start with it | SecurityPartsTest |

## 11. Day 14 addendum: the Notary

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 1 Access control | Anyone reads receipts or makes the Notary sign | Receipts and log: operators, approvers, Legal, admins. Signing leftovers: admins only | AccessControlTest rows, day14-verify step 7 |
| 12 Secrets | The signing key leaks from the app | It stays in OpenBao Transit, not exportable, not deletable; the app only sends bytes to sign | day14-verify step 6 |
| 13 Data exposure | The permanent log becomes a copy of her | Lines are a hash and a signature; certificates hold ids, counts and scores | day14-verify step 7 |
| 17 Integrity | A certificate or log line is edited in the database | Signatures, Merkle roots and signed heads, all recomputed by the audit; triggers against mistakes | NotaryTest `theAuditCatchesEveryEdit...`, day14-verify step 10 |
| 17 | A forger re-signs the log with their own key | The audit asks the vault which key is the Notary's | NotaryTest `aLogReSignedWithAForgersOwnKey...` |
| 17 | An insider with the signing key rebuilds the log | Not preventable from inside. Detectable by anyone holding an older head or receipt | NotaryTest `aWholeNewLog...`, day14-verify step 11 |

**Open:** nobody outside collects the heads automatically yet, and the OpenBao dev server loses the signing key
when it restarts (persistent storage is planned for Day 20).

## 12. Day 15 addendum: the public receipt checker

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 1 Access control | The public door opens more than intended | One list of two GET routes; everything else still needs a key | AccessControlTest `thePublicReceiptChecker...`, day15-verify step 6 |
| 11 XSS | A receipt file smuggles in a script | textContent only; content policy with script hash and Trusted Types | ReceiptCheckerTest `thePagesPolicy...`; injection tried in Chrome |
| 13 Data exposure | The public endpoint leaks who was erased | Hashes, signatures and public keys only. It does show how many certificates exist | ReceiptCheckerTest `thePublicLog...`, day15-verify step 9 |
| 16 Rate limits | Anonymous flooding (each call reads the log) | 30 a minute per address, then 429 | AccessControlTest, day15-verify step 12 |
| 17 Integrity | A forged receipt looks convincing | All checks in the browser; a failed receipt's claims are not shown; amber until the signer is confirmed | ReceiptCheckerTest, day15-verify steps 9 and 11 |

**Open:** the page is served by the company it checks, so a dishonest company could serve a dishonest page. A
saved or independently hosted copy, or `verify_receipt.py`, avoids that. A receipt has a reference number, not a
name, so its owner must compare the number. The per-address limit needs forwarded headers behind a proxy.

## 13. Day 16 addendum: the trained model

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 13 Data exposure | A model keeps what it learned from an erased customer | Exact retraining of her shard, compared with a training from scratch; membership test before the key shred | UnlearningTest, day16-verify steps 8 to 10 |
| 13 | The training pipeline copies her again after a withdrawal | Opt-out list of keyed fingerprints, checked by every run | UnlearningTest `stoppingAiTraining...`, day16-verify step 11 |
| 13 | The model's vocabulary lists names and numbers | Words are hashed; model views show sizes and hashes only | day16-verify step 8 |
| 1 Access control | Someone else trains or queries the model | Company role only | AccessControlTest rows |
| 30 Prod config | The stale-model chaos switch reaches production | The prod guard refuses to start with it | SecurityPartsTest |

**Open:** hashed words can be guessed and checked by someone who has the weights. While a legal hold freezes her
training rows, the model keeps learning from them until the hold ends.

## 14. Day 17 addendum: lineage events

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 13 Data exposure | Personal data in a log that can't delete it | Events carry random ids, a store and a row id only; 7 days retention | LineageEventsTest `announcementsHoldIdsOnly...`, day17-verify step 6 |
| 17 Integrity | A copy is made but never announced, or a crash loses the news | Row and announcement in one transaction; resent until confirmed | day17-verify step 7 |
| 17 | An erasure finishes without knowing a copy | CATCH_UP_EVENTS stops it | day17-verify steps 9 and 10 |
| 10 Input validation | Junk or hostile messages | Strict parsing and size limit; put aside without content, shown as counts and positions | LineageEventsTest `messagesThatCanNeverWork...` |
| 1 Access control | Anyone resolves dead letters | Admins only, by name | AccessControlTest rows, day17-verify step 10 |
| 12/30 | Unencrypted, open Kafka in production | The prod guard demands SASL_SSL | SecurityPartsTest |

**Open:** on the laptop Kafka has no login, so any local program can send events. It could invent passports or mark
copies as deleted. In production, only the company's own accounts may write to the topic (broker ACLs, Day 21/22).

## 15. Day 18 addendum: traces

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 13/14 Data in logs and traces | Prompts, names or addresses end up in the trace store | Allowlisted fields with narrow patterns, and PrivacyGuard in front of the exporter | TelemetryTest, day18-verify step 9 (searches all of Jaeger) |
| 14 | Error messages carry personal data | Only the class name of an error is written | TelemetryTest `anErrorIsNamedButNotQuoted` |
| 5 Untrusted input | A caller writes into our traces through the traceparent header | Ignored; only authenticated requests get a trace | TelemetryTest `aRequestIsNamed...` |
| Availability | The trace store is down or slow | Sent in the background, dropped when full | day18-verify step 11 |
| 30 Prod config | The chatty-traces switch reaches production | The prod guard refuses to start with it | SecurityPartsTest |

**Open:** Jaeger on the laptop has no login (bound to 127.0.0.1). Traces hold random subject ids and staff-visible
timings; in production Jaeger belongs behind a login, with a short retention.

## 16. Day 19 addendum: load

| Item | What went wrong | What stops it now | Test |
|------|-----------------|-------------------|------|
| Integrity of the certificate | After a crash during an index rebuild, she was certified as forgotten while her data was still in the old index files | The old version is untouched until the new one is complete; a missing point forces a rebuild; leftovers are dropped | QdrantVectorStoreTest, VectorErasureServiceTest `aMissingPointProvesNothing`, day19-verify step 5 (searches the raw files) |
| Other people's data | A sentence many customers use was treated as hers, so their identical messages were matched | Phrases others typed too are no longer used to find her | NeedleFinderTest `whatEverybodySaysIsNotHerData` |
| Other people's data | A message written during a rebuild could disappear from the index | Swept over after the switch | QdrantVectorStoreTest `whoeverWritesDuringTheCopyIsNotLost` |
| Availability | A burst used up all database connections and model time | Lanes, shared runs, one waiting connection per lock | day19-verify step 6 |
| New copy of personal data | Vectors of sentences are remembered in RAM | 5 minutes, keyed hash instead of the text, never on disk | SentenceVectorsTest |
| Availability | Calls to the vector store and the key vault had no time limit; a hanging service would have blocked every erasure | Time limits, and a retry only where asking twice is harmless | HttpTest |

The load test raises the rate limits for its own run only. The defaults are unchanged.

## 17. Day 20 addendum: the key vault

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 3 Secrets | The app carries a root token that never expires | AppRole login, 1-hour token, narrow policy; the prod guard refuses fixed tokens | OpenBaoLoginTest, day20-verify step 5 |
| Integrity of the certificate | An old vault backup is restored and destroyed keys work again | Key audit destroys them again and records an incident; ForgetOps never decrypts for a forgotten person | KeyAuditTest, day20-verify steps 7 and 8 |
| Availability | A vault restart destroyed every key | Storage on disk, unseals itself | day20-verify step 6 |
| Availability | Keys missing after a restore go unnoticed until a customer calls | Reported as LOST at the start and every 5 minutes | day20-verify step 9 |
| 14 Logs | Who touched which key? | OpenBao's own audit log (secret values only as a keyed hash) | day20-verify step 7 |
| 3 Secrets | Seal key or app secret in git or logs | `.env` is ignored by git, readable by its owner only; checked in the logs | day20-verify step 9 |

**Open:** the vault speaks plain HTTP on 127.0.0.1. On the server (Day 22) it needs TLS or a private network. The local
root token exists for the check scripts only.

## 18. Day 21 addendum: the server as code

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| Cost | A changed number or a new resource costs money | Limits, `free_check.py`, budget alarm | plan.tftest.hcl, test_free_check.py |
| Network | SSH or the Kubernetes API is open to everybody | SSH from one address, no passwords; the API is not opened at all; Oracle's default list (SSH for all) is emptied | plan.tftest.hcl |
| Supply chain | A manipulated k3s or plugin | Fingerprints in Git | bootstrap_test.sh "is thrown away and never started" |
| 3 Secrets | Kubernetes secrets lie readable on the disk | Encrypted (secretbox) | k3s_test.sh searches the cluster's database |
| 3 Secrets | A hole in the app leads to the seal key | Only the vault's room may reach the server's identity; the old metadata service is off | k3s_test.sh (the app reaches nothing but the vault); on the real server: open |
| Least privilege | A program takes over the server | "restricted" for every room except kube-system | k3s_test.sh |
| Data loss | The first-start script formats a disk with data | Only a disk whose first 16 MB are zeros is formatted; the volume can't be destroyed by OpenTofu | bootstrap_test.sh, 5 kinds of disks |
| 14 Logs | Secrets end up in the cluster's audit log | Metadata only | k3s_test.sh |

Checkov 3.4.20 on infra/: 7 passed, 3 not followed. *Disk backups* on purpose (they would keep destroyed keys). *Own key
for the disk*: Oracle encrypts disks with its own key anyway. *Encryption between server and disk*: to be tried on the
real server, because not every kind of server supports it.

**Open:** none of this has run at Oracle yet. The state file (`infra/terraform.tfstate`) stays on the Mac.

## 19. Day 22 addendum: Kubernetes and GitOps

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| Integrity of the certificate | Events switched off, a copy announced but never read | The erasure stops while anything is waiting; without Kafka the hand-over is direct | LineageEventsTest `switchedOffWithAnnouncementsWaitingMeansNoErasure`, day22-verify step 9 |
| Least privilege | A hole in one program opens the others | Not root, read-only files, no capabilities, no token for the cluster, network rules | test_chart.py, the cluster's own "restricted" rule |
| Supply chain | Whoever can push to Git makes himself admin | Argo CD's project allows five kinds of things in two rooms | day22-verify step 8 |
| 3 Secrets | Secrets in Git or in the image | Made in the cluster; the image holds the jar only | day22-verify steps 4 and 7 |
| 3 Secrets | A new seal key for an old vault (everybody forgotten) | `secrets.sh` stops if the cluster doesn't answer, if one secret is missing, or if the vault's disk exists | tried with a pretend cluster |
| Data loss | A mistake in Git deletes a disk | "Prune=false, Delete=false" on every disk | test_chart.py |
| Availability | One program eats all memory | Memory promised = allowed, the sum fits the free server | test_chart.py |
| 30 Prod config | Development settings in the cluster | The prod profile is on and refuses them | day22-verify step 4 |

**Open:** no TLS between the programs in the cluster (one machine, network rules). The seal key is a Kubernetes secret
until Oracle's key takes over. Images are pinned by version, not by digest.

## 20. Day 23 addendum: the canary person and GitHub Actions

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| Residual data | Deleted rows stay in Postgres' files (34 traces measured) | `DiskSweep`; promises only what was erased before the oldest open transaction, and only if every table was rewritten and no old journal file is left | canary/run.sh walk, "the files of Postgres" |
| Integrity of the certificate | A store says "deleted" and deletes nothing | `SurgeonEraser` looks after every delete | SurgeonEraserTest `aDeleteThatDoesNothingIsNoticedAndNothingIsMarkedErased` |
| Integrity of the certificate | A store lies about that, too | The canary, from outside | day23-verify step 7 |
| New code | A new table with personal data that nobody forgets | `check_map.py` on every pull request | day23-verify step 6, test_canary.py |
| Supply chain | An action on GitHub is replaced by other code | Pinned by full fingerprint | read in ci.yml |
| Least privilege | A pull request changes the repository or the images | Jobs may only read; `image` may write and runs only on main, after all checks | read in ci.yml |

**Known limits:** on the free plan GitHub can't forbid merging a red pull request into a private repository; it only
shows it. The canary uses an answering machine instead of the AI model: she proves the plumbing, not the model (that is
the Adversary's job). She does not visit invoices (the law keeps them), summaries and cached answers.

## 21. Day 24 addendum: the demo

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| Exposure | The demo opens a door into production | It isn't in the app or in the image; `demo/server.py` listens on 127.0.0.1 | read in Dockerfile, .dockerignore |
| Cross-site requests | A website in another tab presses the demo's buttons | Host and Origin are checked, and a header that foreign forms can't send | tried: 403 |
| 3 Secrets | API keys in the browser or in the published recording | Only the little server has them | day24-verify step 4 |
| XSS | What the AI model says becomes part of the page | textContent only; the recording can't leave its place; the page may load nothing | test_demo.py |
| Availability | The same question after an erasure made the chat fail for a living customer | V15: one living passport per place | LineageServiceTest, canary.py ("the shop still works") |
| Availability | An identical return by another customer blocked an erasure for ever | It is the other one's own request | NeedleFinderTest `anIdenticalReturnOfAnotherCustomerIsTheirsUnlessItNamesHer` |

## 22. Day 25 addendum: a public repository

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 3 Secrets | A key was committed once and deleted later: still readable | `scripts/check_public.py` reads the whole history | tried with a planted key that was deleted again: found |
| Supply chain | A pull request by a stranger runs code with our rights | Workflows of forks get a read-only token; the image job runs for `main` only | read in .github/workflows/ci.yml |
| 28 Updates | An update is merged because it's green, and the cluster runs something else | One test compares the versions in docker-compose.yml and in the chart | three of Dependabot's pull requests were red |

## 23. Addendum: the benchmark

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| 1 Access control | `{"remember": true}` keeps details of a person | Same role as the attack itself (OPERATOR); encrypted under her key, in the lineage, destroyed with the key; never in an answer | AdversaryTest |
| 14 SQL injection | The benchmark writes SQL by hand | It runs outside the app, in an empty database of its own, with numbers it invented itself | test_benchmark.py |
| 3 Secrets | Results are published | They hold place names and counts, no person, no key | `scripts/check_public.py` |

## 24. Addendum: the public demo

| Item | What could go wrong | What stops it | Test |
|------|---------------------|---------------|------|
| Foreign input | A visitor's question reaches the AI, the databases and the page | 200 printable characters; sent as JSON; shown as text only, strict Content-Security-Policy | test_gate.py, a visit with HTML as a question |
| Other people's data | The next visitor reads what the last one wrote | New databases and new keys for every visit, in memory only | test_gate.py, robot.py |
| 2 IDOR | Somebody takes over another visit | 192 random bits per visit; without them: 410 | test_gate.py |
| 8 Privileges | A hole in the gate becomes a hole in the server | Not root, no rights, read-only, no Docker; one file is the only way out, and it's only compared | run.sh with a command as content: nothing happens |
| 10 Prompt injection | The AI is talked into something | It can only answer. Its network has no way out | live.yml tries to reach the internet |
| 16 Denial of service | One person blocks everybody | Limits per address, per visit and in time. Many addresses together can still fill the queue | test_gate.py |
| 15 Spoofing | A visitor pretends to have another address | X-Real-IP counts only behind our own proxy, which overwrites it | test_gate.py |
