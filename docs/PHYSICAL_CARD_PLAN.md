# Physical card demo: implementation plan

Status: **implemented** on branch `Milestone-4`. What differs from this plan is listed in section 8.
Delivery: **one combined delivery on branch `Milestone-4`** (backend), with UI branch `Physical-cards-and-Agentic-cards`. There are no sub-milestones and no partial hand-overs.
Sources: [CLAUDE_CODE_PROMPT.md](CLAUDE_CODE_PROMPT.md) (wins), [design-amendments.md](design-amendments.md), [PHYSICAL_CARD_SPEC.md](PHYSICAL_CARD_SPEC.md).

## 0. Baseline (run 2026-11-29, before any change)

| Check | Result |
|---|---|
| Backend `git status` | Branch `Milestone-4` at `f9df2d3` (same as `main`). Only the two new docs are untracked |
| UI `git status` | Branch `Physical-cards-and-Agentic-cards`, identical to `main`, clean |
| `infra\scripts\build.cmd` | BUILD SUCCESS, 69 tests, 0 failures (ArchitectureTest 10, history and replay 5, workflows 25, ...) |
| `npm run typecheck` / `npm test` / `npm run build` | Pass / 31 of 31 / pass |
| `run-scenarios.ps1` | 31 passed, 1 failed. `tc16` failed because of a timing problem in the script, not the product (see below) |
| `e2e/run.mjs` | Not run: needs the backend, the dev server and Chrome running together |

Work continues on these two branches, which are already new and taken from `main`.

**Why `tc16` failed (it already fails before any change):**

- `tc13` and `tc16` both start while card creation is set to fail.
- `tc13` turns the failure off as soon as its own request parks.
- If `tc16`'s retries haven't run out by then, its next retry succeeds. It never parks, its CANCEL gets a 503, and it ends `ACTIVE`.

The fix is to wait until both requests have parked before turning the failure off. This fix is the first change, so the suite has a clean baseline.

## 1. Key design decisions

### 1.1 Card type

`CardType` stays `VIRTUAL, PHYSICAL, AGENTIC`, unrenamed. A new `FundingType { DEBIT, CREDIT }` goes on a new input record, `PhysicalCardRequest`. `CardRequest` and `VirtualCardWorkflow` stay untouched, so their histories still replay.

- The API accepts `cardType: PHYSICAL` with `fundingType`.
- `VIRTUAL` and `AGENTIC` are refused with `400 UNSUPPORTED_CARD_TYPE`. This also applies on the reissue path.
- Products are `PHYSICAL_DEBIT_STANDARD` and `PHYSICAL_CREDIT_STANDARD`, with an optional `..._PREMIUM` of each.

### 1.2 One workflow per journey, shared stages as plain workflow classes

| Workflow type (new) | Journey | Spec |
|---|---|---|
| `PhysicalCardWorkflow` | New issuance | 1-47 |
| `CardRecoveryWorkflow` | Problem case | C1-C12 |
| `CardReplacementWorkflow` | Damaged or faulty card | P1-P14 |
| `PhysicalReissueWorkflow` | Lost, stolen, misused, not received, details changed | I1-I15 |
| `CardRenewalWorkflow` | One expiring card | N1-N14 |
| `RenewalSweepWorkflow` | "Run renewal check": finds expiring cards and starts one renewal each | N1 |

How the stages are shared:

- Production (26-33), delivery (34-38) and activation (39-44) are written once, as classes in `workflows`: `ProductionStage`, `DeliveryStage`, `ActivationStage`, `CardCreation` and `DecisionGate`.
- Each journey calls them inline, so each request keeps one history and one progress list. Its signals and updates also reach one workflow.
- `engine-core` gains only generic capabilities: planned steps with spec ID and stage, a skipped state, attempts, the awaited actor, and a pace timer (A9).
- Every journey interface extends a shared, unannotated `PhysicalJourney` interface. It holds the query `progress`, the updates `review` and `cancel`, and a new signal `partnerEvent`, so every journey takes the same calls.

Why inline classes rather than a child "fulfilment" workflow:

- A child workflow splits one customer request across two histories and two progress lists.
- Partner events and the customer's OTP and PIN actions would have to find the child's workflow ID.
- Nothing is copied either way.

**`ReissueWorkflow` is superseded for physical cards, not extended.** It stays registered, unchanged and tested, and is used only by the virtual card path that comes back later. Reasons:

1. Its input embeds a virtual `CardRequest`, and it delegates all work to a `VirtualCardWorkflow` child. Physical reissue (I1-I15) needs consent, an eligibility decision, production, delivery and activation inside the journey.
2. Changing its plan or input would break replay of its existing histories, and its 4 tests.
3. The spec's reissue and replacement are different journeys, while the old workflow mixes them: its reasons are lost, stolen, damaged and expired.

### 1.3 Workflow IDs and routing (A5)

| Workflow | ID |
|---|---|
| Every physical journey (issue, replace, reissue, renew) | `card-{tenant}-{requestId}`, the scheme virtual issuance already uses |
| Recovery case | `case-{tenant}-{caseId}` |
| Renewal sweep | `renewal-sweep-{tenant}-{runId}` |

- **Effect on existing endpoints:** `GET /v1/card-requests/{id}`, `/approvals`, `/cancel` and webhook routing work unchanged for every physical journey.
- **Child request IDs:** requests started by a workflow get deterministic IDs. Recovery to reissue uses `{caseId}-ri`, and renewal uses `rn-{cardId}-{expiryYYMM}`. A second start is refused as a duplicate.
- **Key length:** keys are capped at 48 characters, so a derived ID stays within 64.

### 1.4 Statuses

- **Card status (`CardStatus`):** add `TEMP_LOCKED`, `REPLACED`, `EXPIRED` and `CLOSED`, as the prompt asks. `BLOCKED` means hotlisted and is labelled "Hotlisted (permanently blocked)". `SHIPPED` stays the spec's "Dispatched" (A6 wins). `CREATED` is the spec's "Inactive".
- **Three more card statuses (decided, conflict K2):** `PRODUCED`, `PRODUCTION_FAILED` and `RETURNED` are also added, because the spec's card status table needs them. Adding values renames nothing.
- **Request status (new `RequestStatus`):** `RECEIVED`, `IN_CHECKS`, `PENDING_CUSTOMER`, `IN_REVIEW`, `APPROVED`, `COMPLETED`, `REJECTED`, `EXPIRED`, `CANCELLED`. It is added to `CardProgress` as `requestStatus`, beside the existing `status`, which stays the card status.
  - `DRAFT` exists only in the browser wizard.
  - `EXPIRED` is demonstrable: a "pending customer" wait that times out.
- **Step state (`StepState`):** add `SKIPPED` ("not applicable here"), for example credit assessment on a debit card, or the PIN step when the PIN carries over.
- **Who owns card state (temporary, a new amendment):**
  - The mock processor owns current card state and refuses invalid transitions with `409 INVALID_CARD_STATE`. Examples: unlocking a hotlisted card, or replacing a card that is already replaced.
  - Workflows write each change there. `GET /v1/cards/{cardId}` and `GET /v1/cards?customerRef=` read it.
  - This also fixes the "two reissues of one card" limitation.
  - It is replaced by the card service later.

### 1.5 Progress entries

- **New `StepRecord` fields:** `specId` (`"12"`, `"C4"`, `"P10"`), `stage`, `parentSpecId` (used by P10, I11, N9 and similar to group 26-33), `attempt`, `waitingOn` (`CUSTOMER`, `OPERATOR`, `BUREAU`, `COURIER`, `SYSTEM`), and `note`, a short code or reference that is never free text from a user.
- **Plan:** `StepRunner` takes a plan of `PlannedStep(name, specId, stage, parentSpecId)`. The existing `List<String>` constructor stays for the virtual flow.
- **Text lives in the UI:** plain-language names and business rules live in a UI table keyed by spec ID, so history carries no prose.
- **Steps 1-8** are recorded as `DONE` from the submitted data. Step 6's note carries the consent version and its time.

### 1.6 Decisions: one channel for operator and customer

- **Every pause is a `ReviewKind`.** `pendingReview` gains `actor` (`OPERATOR` or `CUSTOMER`) and `allowedActions`, so the UI shows exactly the right buttons.
- **The existing `review` update carries them all.** `ReviewDecision` gains optional `role`, `reasonCode`, `limitMinor`, `controls` and `choice`. A secondary constructor keeps today's call sites.
- **The validator enforces** the allowed actions, the actor's role, and a reason code from the kind's list for every rejection. It also refuses `SELF_APPROVAL_NOT_ALLOWED` when `reviewer == raisedBy` on a staff-assisted request.
- **Decision mode** is part of the request input:
  - `ASK`, the default, parks at every decision in the table. The mock's result is shown as a recommendation.
  - `AUTOMATIC` passes clean results and parks only on exceptions: KYC needs review, a possible sanctions match, a fraud signal, credit lower or decline, a staff-assisted final decision, or retries exhausted.

| Kind (new unless noted) | Actor | Actions |
|---|---|---|
| `KYC_REVIEW` (existing) | Operator | APPROVE, REJECT |
| `SANCTIONS_REVIEW` | Operator | CLEAR, REJECT |
| `FRAUD_REVIEW` / `FRAUD_HOLD` | Operator | CLEAR, HOLD, REJECT / CLEAR, REJECT |
| `CREDIT_DECISION` | Operator | APPROVE_LIMIT, OFFER_LOWER_LIMIT, REJECT |
| `LIMIT_OFFER` | Customer | ACCEPT, DECLINE |
| `FINAL_DECISION` | Operator | APPROVE, REJECT, REQUEST_INFO |
| `MORE_INFO` | Customer | PROVIDE_INFO (times out to request `EXPIRED`) |
| `ELIGIBILITY_REVIEW` (I5, P4, N2) | Operator | APPROVE, REJECT |
| `RETRIES_EXHAUSTED` (existing) | Operator | RETRY, CANCEL |
| `BUREAU_REJECTED`, `PRODUCTION_FAILING` | Operator | RETRY (resend or remake), CANCEL (close card, reverse fee) |
| `ACTIVATION`, `PIN_ENTRY`, `CONTROLS` | Customer | START / PIN_SET / SAVE, SKIP |
| `OTP_LOCKED` | Operator | RETRY (reset after strong verification), CANCEL |
| `CREDIT_OTP_CONSENT` | Customer | CONSENT (via OTP), DECLINE |
| `RENEWAL_OFFER` | Customer | CONTINUE, DECLINE (times out to CONTINUE) |
| `CASE_*` (found or not, transactions, captured card, next journey) | Customer or operator | See recovery |

### 1.7 Partners (new ports, HTTP adapters and mocks, with the existing failure injection)

| Port | Mock behaviour (steered by reference text, as KYC is today) |
|---|---|
| `CoreBankingPort` | Account check (`frozen`/`dormant` makes it ineligible), open-application register and release (step 10), credit card account and billing cycle (18), fee charge, waive and reverse (19) |
| `ScreeningPort` | Sanctions (`match` gives a possible match), fraud (`recentchange` gives a hold) |
| `CreditPort` | Income band: HIGH approves, LOW offers a lower limit, NONE declines |
| `BureauPort` | Batch, print data (a heartbeating activity: the planned M4 heartbeat demo), submit, pack, reconcile counts |
| `CourierPort` | Dispatch, redispatch, destroy |
| `OtpPort` | Send OTP (worker). Verification: see below |
| `CardLifecyclePort` | Processor: create physical card (fake card number kept inside the mock), attributes, "HSM" security values (simulated), controls, PIN status, activate, network sync, lock, unlock, hotlist, close, retire, expire, find expiring |

- **Partner events** follow the existing callback route: demo button → `POST /mock-admin/events/{tenant}/{requestId}` → mock checks the order of events → webhook `POST /v1/webhooks/partner` → API signals `partnerEvent` on `card-{tenant}-{requestId}`.
  - Events: bureau accepted or rejected, produced, quality check failed, dispatched, delivered, delivery failed, returned, and first use.
  - The mock knows the request ID from the idempotency key, as it does today.
  - The workflow ignores duplicate event IDs and keeps events that arrive early.
  - `GET /mock-admin/events/{tenant}/{requestId}/next` tells the demo panel which buttons are possible now.
- **ATM capture** goes through the processor webhook: `ATM_CAPTURED` makes the API start a `CardRecoveryWorkflow` (the bank detected it, C1). The event ID is the case ID, so a repeat is ignored.
- **OTP never enters history.** The UI sends the code to `POST /v1/card-requests/{id}/otp`. The API checks it with the OTP mock over its own small HTTP client (no ports or adapters, so `ArchitectureTest` still passes) and sends the workflow only `{verified, attemptsLeft}`.
  - The demo code is fixed, shown on screen, and allows 3 attempts.
  - Decided (conflict K9): verifying in an activity would put the code into history, so it isn't done there.
- **PIN never leaves the browser.** The page checks 4 digits, discards the value and sends `PIN_SET`. It is labelled as a simulation.

### 1.8 Settings and demo pace

- **Timings:** `TenantSettings` grows physical timings, all in seconds and all passed as workflow input:
  - activation window, reminder interval, credit OTP consent window
  - delivery attempts and holding period, maximum remakes
  - customer response windows, first-use wait
  - renewal lead time, controls window
- **Pace:** the request input carries `demoPaceSeconds` (0, 1 or 3). `StepRunner.pace()` runs `Workflow.sleep` before each automatic step: a durable timer, deterministic.

### 1.9 Point of no return and cancel (A2, A7)

- `markPointOfNoReturn()` runs **before** `submitToBureau` (step 28).
- `cancel` stays an update with a validator, and is refused from then on with `CANNOT_CANCEL`.
- Before that point, compensation runs in reverse: close the card record, release the card number, reverse the fee, close the credit card account, release the application slot.
- Each compensation is registered **before** its call (A3).

### 1.10 Lists and "Things that will silently break"

- **List endpoint (decided, pulled forward from M7, conflict K11):** `GET /v1/card-requests?journey=&pendingActor=&customerRef=`, read from Temporal visibility. New keyword search attributes: `Journey`, `PendingActor` and `CustomerRef`. `CustomerRef` is a reference, not personal data.
  - Without it, bank-started renewals and ATM-capture cases never appear in a browser, and the customer and operator views can't use two different browsers.
  - Local tracking stays as a fallback.
- `TemporalPlatformRecords` queries all issuing workflow types. Reconciliation rules:
  - `TEMP_LOCKED`, `BLOCKED`, `REPLACED`, `EXPIRED` and `CLOSED` at the processor, after a completed issuance, are lifecycle changes, not mismatches.
  - A usable card at the processor for a rejected or cancelled request is a mismatch.
  - Production counts (ordered = produced + failed) are on the production board.
- Worker `application.yml` registers the new workflows and activity beans. `start-temporal.cmd` and `run-scenarios.ps1` register the new search attributes.
- `CardActivitiesImpl.validateRequest` stays virtual-only and is used only by the virtual flow; physical validation is a new activity. `CardRequestController` routes by card type. `ReissueController` reads the old card's type from the processor and refuses virtual.
- The UI says on every list and request page: "Closed requests are deleted after 24 hours (Temporal retention)."

## 2. Scope and build order (one delivery)

Everything below ships together as **Milestone 4**, on one branch, in one hand-over. The prompt's five milestones become an internal **build order**, not stopping points. I don't stop between work packages. Each package ends with the backend build and UI checks green, so the branch never sits broken, and a package is never left half done to start the next.

| # | Work package | Includes |
|---|---|---|
| W0 | Baseline fixes | `tc16` script race. Virtual feature flag (K12). Guard tests for the "silently break" list (section 3.6) |
| W1 | Contracts and engine | New records and enums, `PlannedStep`, `SKIPPED`, attempts, awaited actor, pace, extended `ReviewKind`, `ReviewAction` and `ReviewDecision` with validator rules |
| W2 | Partners | Seven ports, HTTP adapters, mocks with failure injection, card state machine at the processor, partner events, next-event endpoint, ATM capture, OTP verify |
| W3 | Shared stages | `CardCreation`, `ProductionStage` (with remake and bureau reject), `DeliveryStage` (redispatch, hold, destroy), `ActivationStage` (OTP, PIN, controls, non-activation, first use), `DecisionGate` (ASK and AUTOMATIC, separation of duties) |
| W4 | Journeys | Issuance 1-47, recovery C1-C12, replacement P1-P14, reissue I1-I15, renewal N1-N14, renewal sweep and its schedule, hand-overs between journeys, supersede signal |
| W5 | API | Card-type routing, physical start endpoints, list endpoint, card read path, OTP endpoint, partner webhook, renewal check, case endpoints. Reconciliation rules |
| W6 | Infra | Worker registration, search attributes in `start-temporal.cmd` and the scenario runner, tenant timings, new scenarios |
| W7 | UI | View switch, wizard, request page (stage bar, step list, panels), card and case pages, operator queue, production and delivery board, renewals, demo panel, pace, virtual text removed, tours, checklist |
| W8 | Verification and docs | Workflow tests, replay fixtures, card-number scan, `run-scenarios`, `e2e/run.mjs`. Both READMEs, `architecture.md`, `frontend-context.md`, amendments A13+, `DEMO.md` |

**Done means** the prompt's list, all at once:

- `build.cmd`, `npm run typecheck`, `npm test` and `npm run build` pass.
- There are time-skipping workflow tests for every journey, rejection and compensation.
- Replay and the card-number scan cover every new workflow.
- `run-scenarios` and `e2e/run.mjs` are updated and pass.
- All docs and `DEMO.md` are written.

The final hand-over says what ran and what didn't.

**Tests by area:**

| Area | Tests |
|---|---|
| Issuance | Happy debit, happy credit. Each rejection: account, duplicate, KYC, sanctions, fraud, credit, final. Lower offer accepted and declined. More information provided, or expired. Fraud hold then clear. Self-approval refused. Cancel compensates in reverse. Cancel refused after the point of no return. Duplicate and early events. Pace timer |
| Production and delivery | Remake after a failed quality check, then the limit leads to `PRODUCTION_FAILING`, then CANCEL compensates. Bureau reject then resend. Delivery failed then redispatch. Limit reached, then held, destroyed, `CLOSED`, fee reversed |
| Activation | OTP ok, OTP lockout then reset. PIN set. Controls saved, skipped or timed out. Debit expiry leads to `BLOCKED`. Credit expiry with consent continues; without consent, `CLOSED`. First use approved, declined, or not observed |
| Recovery | Each of the nine reasons. Unlock refused on a hotlisted card. ATM capture, with the duplicate event ignored. Hand-over to replacement and to reissue. Close-card request. Supersede of a running journey |
| Replacement, reissue, renewal | Happy path of each. Eligibility rejection. PIN carried over versus a new PIN. Old card `REPLACED`, `CLOSED` or `EXPIRED`. Renewal declined. Second replacement of the same card refused |
| Architecture | `ArchitectureTest`. Replay of checked-in histories for every journey. Card-number scan of every journey's history. Guard tests (section 3.6) |

## 3. Temporal: what the prompt leaves out, and designing for change

Temporal stays the engine for every journey. The prompt doesn't spell out several Temporal concerns, and the Temporal code will keep changing as later requirements arrive (virtual and agentic cards, tenant configuration, the card service, the durable idempotency table, multi-tenant isolation). This section covers both.

### 3.1 Temporal items the prompt doesn't mention, now in scope

| Item | How it is handled |
|---|---|
| Heartbeat demo (planned for M4 in `architecture.md`, and the reason the M3 amendments moved reconciliation earlier) | `preparePrintData` (step 27) is a heartbeating activity on `LONG_RUNNING_HEARTBEAT`. A worker killed mid-step resumes from the last record it heartbeated. Covered by a scenario |
| Schedules | The renewal sweep gets a Temporal Schedule like the reconciliation one (`ReconciliationSchedules`), **created paused**. The operator button triggers it once. This covers the spec's "run regularly" (N1) while keeping the prompt's button |
| Child workflows and parent-close policy | Recovery to replacement or reissue, and the sweep to renewal, start children with `ParentClosePolicy.ABANDON` and deterministic IDs. The parent waits only until the child has started, so a case can close (C12) while the new card is still in production |
| Calls between workflows | Recovery uses an external workflow stub to signal `cardSuperseded` to a journey that is still running for the same card (K10, K7). The target ID comes from the processor's record of the card's origin request, never from visibility (A5) |
| Timers raced against signals | Every wait (bureau, courier, customer, OTP consent, activation window, old card expiry, holding period) is `Workflow.await(timeout, condition)` with its timeout from input, so the time-skipping tests cover every timeout branch |
| Update validators | Every decision and cancel is refused in its validator before it enters history: wrong kind, wrong role, missing reason code, self-approval, past the point of no return, finished |
| Idempotent update IDs | The existing `Idempotency-Key` to update-ID mapping is reused for every new action, including OTP results sent by the API |
| Search attributes | `Journey`, `PendingActor` and `CustomerRef` are added to `SearchAttributeNames.ALL`, `start-temporal.cmd` and the scenario runner, and upserted by `StepRunner` |
| Retention | 24 hours, stated in the UI. Card state outlives it because the processor owns card state |
| Task queue and worker registration | One task queue (`issuance-dev`), all new workflows and activity beans registered, enforced by a guard test (3.6) |

### 3.2 Versioning: how the code can change later without breaking running requests

- **Before merge:** no physical runs exist outside this branch, so the new workflows are written without `Workflow.getVersion`. Dev requests started by an earlier build of the branch must be finished or reset first, and `DEMO.md` says so.
- **At merge:** replay fixtures are checked in. These are exported histories of each journey's main paths (happy, rejection, compensation, remake, redispatch, recovery hand-over), stored in `architecture-tests/src/test/resources/histories/`. `WorkflowReplayer` replays them on every build. A change that would break a run in flight fails the build, rather than being found in production.
- **After merge (rule written into `design-amendments.md`):**
  - A change to the order of a workflow's commands goes behind `Workflow.getVersion(changeId, DEFAULT_VERSION, n)`, gets a new fixture, and keeps the old fixture.
  - `getVersion` is removed only after the old runs have passed retention.
  - Worker Versioning (build IDs) is noted as the alternative once there are several deployments; it isn't adopted now.
- **Names are the public contract:** workflow types, signals, updates, queries, step names and spec IDs live as constants in `contracts`. New ones are added; existing ones are never renamed (prompt rule).

### 3.3 Evolving contracts safely

- **Input and progress records** gain only nullable fields, with defaults applied inside the workflow. Old histories then deserialise into new code. Temporal's default converter turned out to refuse unknown fields, so the API and worker share `PlatformDataConverter`, which ignores them. `MessageCompatibilityTest` checks both directions.
- **Enums** grow at the end, and every `switch` has a default branch. The UI shows an unknown status or step state as neutral rather than failing.
- **Step plans** come from a per-journey table in `workflows`: a list of `PlannedStep`. Adding a step is a data change plus versioning, not a rewrite.
- **Progress text** (plain names and rules) lives in the UI, keyed by spec ID, so wording changes never touch history.

### 3.4 Extension points for the requirements still to come

| Coming later | Prepared by |
|---|---|
| Virtual and agentic cards return (M5) | Journeys are built as *check, then create, then fulfil, then activate*. `Fulfilment` is an interface: `PhysicalFulfilment` (production and delivery) now, and a `DigitalProvisioning` variant later. `ActivationStage` is a separate stage, so the `activationHold` that A1 needs for agentic cards (M5) has one place to go. The virtual flag (K12) turns the API path back on |
| Tenant and product configuration (M6) | Every timing, limit, product, fee rule, PIN carry-over and decision-mode default is in a `JourneyPolicy` built by the API from tenant settings and passed as workflow input. M6 then only changes where the policy comes from |
| Card service owns card state | Workflows talk to `CardLifecyclePort`. Moving ownership from the mock processor to a card service is an adapter change. `TemporalPlatformRecords` is kept behind `PlatformRecordsPort` |
| Durable idempotency table (A4, M7) | Until then, the step-10 open-application register and the processor's creation-key check stop a reused key after retention from producing a second plastic for the same account and product. Written up as a known limitation |
| Full API and OpenAPI (M7) | The list endpoint follows M7's planned shape: filters, and paging with a `nextPageToken` from visibility |
| Multi-tenant isolation (M8) | Nothing new is shared between tenants. Mock state, events and schedules are all keyed by tenant |

### 3.5 History size and long journeys

- **Remakes, redispatches and OTP attempts are capped** by policy, so a journey's history stays bounded.
- **The event de-duplication set** keeps only events for this request, which also stays bounded.
- **The renewal sweep pages through expiring cards** and calls continue-as-new after each page of 25, so a large card base doesn't grow one history without limit.
- **Journeys never need continue-as-new.** Each journey is one request, with a few hundred events even on its longest path.

### 3.6 Guard tests against the "silently break" list

Small tests in `architecture-tests` fail the build when someone forgets one of these:

- Every `@WorkflowInterface` implementation is listed in the worker's `application.yml`, and every activity implementation is a registered bean.
- `SearchAttributeNames.ALL` matches the `--search-attribute` list in `start-temporal.cmd` and `run-scenarios.ps1`.
- `TemporalPlatformRecords` queries every workflow type that issues a card.
- Every `ReviewKind` has a label and an action list in the UI's `labels.ts`. This is a JSON export compared by the UI unit test.

## 4. Frontend outline

- **Top bar:** Customer / Operator switch, an "Acting as" name for operators, and a demo pace selector. The tenant stays in the URL.
- **Customer:**
  - `/:tenant/apply` wizard: card type → disclosure (Key Fact Statement for credit) → details → consent (starts **unticked**) → documents → review and submit. Defaults as in the prompt, and the scenario picker is kept.
  - My requests and cards.
  - Request page: stage bar, step list, and a "What we need from you" panel for offers, more information, activation, OTP, PIN, controls and renewal decline.
  - `/:tenant/cards/:cardId`: live state, controls, report a problem, ask for a replacement, close the card (K7).
  - `/:tenant/cases/:id`.
- **Operator:**
  - `/:tenant/ops`: decision queue from the list endpoint, with local tracking as fallback.
  - The request page in operator mode, with Approve and Reject panels and reason codes.
  - `/:tenant/ops/production`: production and delivery board.
  - `/:tenant/ops/renewals`: "Run renewal check".
  - Reconciliation, as today.
- **Demo panel on every request page:** the next possible partner event as a button, plus failure buttons (quality check fail, bureau reject, delivery fail, return, ATM capture, first use, make card near expiry).
- **Kept:** routing, polling, idempotency-key handling, the `newKey()` guard, the guide and tour, and the technical-details switch. Every virtual-card text and value is updated in the files the prompt lists.

## 5. Traceability

Columns: **Spec ID** · **Workflow** (`PCW` = PhysicalCardWorkflow, `REC` = CardRecoveryWorkflow, `RPL` = CardReplacementWorkflow, `RIS` = PhysicalReissueWorkflow, `RNW` = CardRenewalWorkflow, `SWP` = RenewalSweepWorkflow) · **Step name** in `progress` · **Completed by** · **UI screen**. "Simulated" means the step runs and is recorded, but a mock stands in for something that can't be real here.

### 5.1 Issuance, request and consent (stage REQUEST)

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| 1 | PCW | `requestReceived` | Customer, wizard submit (channel recorded) | Apply wizard |
| 2 | PCW | `identifyCustomer` | Recorded from submission (existing customer reference). **Partly not demonstrable:** onboarding a new customer is out of scope, so the wizard stops with "onboard first" | Apply wizard, step 1 |
| 3 | PCW | `chooseCard` | Recorded. Eligible products come from a mock product list (segment and age rules simulated) | Apply wizard, card type |
| 4 | PCW | `discloseTerms` | Recorded with the disclosure version (Key Fact Statement for credit) | Apply wizard, disclosure |
| 5 | PCW | `captureDetails` | Recorded: name-on-card reference, address reference, delivery method. Add-ons not applicable | Apply wizard, details |
| 6 | PCW | `takeConsent` | Recorded with the consent version and time. The box starts unticked | Apply wizard, consent |
| 7 | PCW | `collectDocuments` | Recorded document references (credit: income declaration). **Simulated:** no file storage | Apply wizard, documents |
| 8 | PCW | `acknowledgeRequest` | Workflow: the reference is the request ID, and a retry returns the same request | Request page |

### 5.2 Issuance, checks and decision (stage CHECKS)

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| 9 | PCW | `checkCompleteness` | Activity. If items are missing, the request is pending the customer (`MORE_INFO`) | Request page, customer panel |
| 10 | PCW | `checkDuplicates` | Core banking mock (open application per account and product, cards-per-account) | Request page |
| 11 | PCW | `checkAccount` | Core banking mock (debit: active savings or current account). Credit: `SKIPPED` | Request page |
| 12 | PCW | `checkKyc` | KYC mock, then an operator `KYC_REVIEW` (ASK, or AUTOMATIC on needs-review) | Operator queue, request page |
| 13 | PCW | `screenSanctions` | Screening mock, then an operator `SANCTIONS_REVIEW` | Operator queue, request page |
| 14 | PCW | `checkFraud` | Screening mock, then an operator `FRAUD_REVIEW` or `FRAUD_HOLD` | Operator queue, request page |
| 15 | PCW | `assessCredit` | Credit mock, an operator `CREDIT_DECISION`, then optionally a customer `LIMIT_OFFER`. Debit: `SKIPPED` | Operator queue; customer offer panel |
| 16 | PCW | `manualReview` | Operator `FINAL_DECISION`. Separation of duties enforced. REQUEST_INFO leads to `MORE_INFO` | Operator queue, request page |
| 17 | PCW | `informDecision` | Notification mock. A rejection ends here with a reason code shown to the customer | Request page |

### 5.3 Issuance, account and card creation (stage CREATION)

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| 18 | PCW | `setUpAccountLink` | Core banking mock: debit links the account; credit opens a card account and billing cycle. Undo: `closeCardAccount` | Request page |
| 19 | PCW | `decideCharges` | Core banking mock: fee or waiver. Undo: `reverseFee` | Request page |
| 20 | PCW | `reserveCardNumber` | Processor mock, from the BIN range. The number stays inside the mock. Undo: `releaseCardNumber` | Request page (card ID only) |
| 21 | PCW | `setCardAttributes` | Processor mock: expiry and usage | Request page |
| 22 | PCW | `createSecurityValues` | Processor mock. **Simulated HSM** | Request page |
| 23 | PCW | `createCardRecord` | Processor mock: card is Inactive (`CREATED`). Undo: `closeCardRecord` | Request page, card page |
| 24 | PCW | `setDefaultControls` | Processor mock: domestic ATM and shop only (India default) | Request page |
| 25 | PCW | `setUpGreenPin` | Processor mock: PIN pending | Request page |

### 5.4 Issuance, production (stage PRODUCTION)

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| 26 | PCW | `addToBatch` | Bureau mock (cut-off and priority). **Simplified:** one card per batch | Production board |
| 27 | PCW | `preparePrintData` | Heartbeating activity (`PERSONALIZED`). **Simulated** chip profile | Production board |
| 28 | PCW | `submitToBureau` | Bureau mock (`IN_PRODUCTION`). The point of no return is set **before** this step | Production board |
| 29 | PCW | `awaitBureauReceipt` | Bureau event ACCEPTED or REJECTED (demo button). Rejected leads to operator `BUREAU_REJECTED` | Demo panel; operator queue |
| 30 | PCW | `makeCard` | Bureau event PRODUCED or QC_FAILED (demo button) | Demo panel |
| 31 | PCW | `qualityCheck` | Workflow: a failed check is logged as a spoiled card and the card is remade, up to a limit, then `PRODUCTION_FAILING` | Demo panel, production board |
| 32 | PCW | `packCard` | Bureau mock: card matches letter and address, no PIN included. **Simulated** | Production board |
| 33 | PCW | `reconcileBatch` | Bureau mock counts (ordered = produced + failed), giving `PRODUCED`. **Simulated** blank stock | Production board, reconciliation |

### 5.5 Issuance, delivery (stage DELIVERY)

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| 34 | PCW | `dispatchCard` | Courier mock order, then courier event DISPATCHED (`SHIPPED`) | Demo panel, delivery board |
| 35 | PCW | `notifyTracking` | Notification mock, best effort. Tracking reference only | Request page |
| 36 | PCW | `trackShipment` | Courier events (demo buttons) | Demo panel, customer tracking |
| 37 | PCW | `confirmHandover` | Courier event DELIVERED with recipient verified (`DELIVERED`, A6) | Demo panel |
| 38 | PCW | `handleFailedDelivery` | Courier events DELIVERY_FAILED or RETURNED. Limited redispatch, then hold timer, destroy, `CLOSED` and fee reversed. Delivered first time: `SKIPPED` | Demo panel, delivery board |

### 5.6 Issuance, activation to closure (stage ACTIVATION)

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| 39 | PCW | `startActivation` | Customer `ACTIVATION` START (app). Other channels not demonstrable | Customer request page |
| 40 | PCW | `verifyCustomer` | Customer OTP checked by the API with the OTP mock. 3 wrong attempts lead to operator `OTP_LOCKED` | Activation panel; operator queue |
| 41 | PCW | `setPin` | Customer `PIN_ENTRY`. The PIN is checked and discarded in the browser. **Simulated** | PIN screen |
| 42 | PCW | `activateCard` | Processor mock (`ACTIVE`). Repeating it changes nothing | Request page |
| 43 | PCW | `syncNetwork` | Processor mock. **Simulated** network and switch | Request page |
| 44 | PCW | `offerControls` | Customer `CONTROLS` SAVE or SKIP; the window times out to the defaults | Controls panel |
| 45 | PCW | `followUpActivation` | Workflow timers: reminders, then at the deadline debit becomes `BLOCKED` and credit asks for `CREDIT_OTP_CONSENT` (no consent: `CLOSED`) | Request page |
| 46 | PCW | `firstUse` | Processor event FIRST_USE (demo button: approve or decline with a reason). None in the window: recorded "not observed". **Simulated** authorisation | Demo panel |
| 47 | PCW | `closeRequest` | Workflow: fee settled, records complete, retention noted (`COMPLETED`) | Request page |

### 5.7 Recovery

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| C1 | REC | `openCase` | Customer "Report a problem" (card page), or the bank (ATM capture event) | Card page; demo panel |
| C2 | REC | `verifyReporter` | App session (**simulated**). The protective block never waits for this check | Case page |
| C3 | REC | `classifyProblem` | Workflow from the reason (an unclear reason is treated as the riskier one) | Case page |
| C4 | REC | `protectCard` | Processor mock: misplaced or ATM capture gives `TEMP_LOCKED`; lost, stolen, fraud or not received gives `BLOCKED` at once; close requested gives `CLOSED` (K7); PIN or damage reasons give `SKIPPED` | Case page, card page |
| C5 | REC | `syncChannels` | Processor mock. **Simulated** switch, network and phone wallets | Case page |
| C6 | REC | `confirmToCustomer` | Notification mock with the case reference | Case page |
| C7 | REC | `reviewTransactions` | Customer `CASE_TRANSACTIONS`: all mine, or report unknown. **Not demonstrable:** the dispute process itself (a dispute flag is recorded) | Case page |
| C8 | REC | `unlockFoundCard` | Customer `CASE_FOUND` with OTP, giving `ACTIVE`; "not found" leads to C11 reissue. Temporary locks only, and the processor refuses unlocking a hotlisted card | Case page |
| C9 | REC | `recoverPin` | Customer: forgotten PIN means a new green PIN; too many attempts means OTP first, then the PIN | Case page, PIN screen |
| C10 | REC | `handleCapturedCard` | Operator `CASE_CAPTURED`: return to the verified customer (unlock), or destroy (hotlist, then replacement) | Operator queue, case page |
| C11 | REC | `chooseNextJourney` | Customer `CASE_NEXT`: nothing, replacement or reissue, with consent. Starts the next journey | Case page |
| C12 | REC | `closeCase` | Workflow: actions, times and evidence recorded | Case page |

### 5.8 Replacement

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| P1 | RPL | `openReplacement` | Customer (card page) or bank; the reason is recorded | Card page |
| P2 | RPL | `verifyIdentity` | Customer OTP (same as step 40) | Request page |
| P3 | RPL | `confirmNotAtRisk` | From submission: still held or known destroyed. Otherwise the request ends and a recovery case opens | Request page |
| P4 | RPL | `checkEligibility` | Core banking mock, then operator `ELIGIBILITY_REVIEW` | Operator queue |
| P5 | RPL | `confirmAddress` | From submission; a changed address is verified by the core banking mock | Request page |
| P6 | RPL | `consentToFee` | Recorded consent; the fee is waived when the card was faulty (the bank's fault) | Replacement form |
| P7 | RPL | `createReplacementRecord` | Processor mock: same number, new expiry and sequence. Undo: close it | Request page |
| P8 | RPL | `securityAndControls` | Processor mock (**simulated** HSM, current defaults) | Request page |
| P9 | RPL | `setOldCardInterim` | Processor mock: old card stays `ACTIVE` (safe) | Card page |
| P10 | RPL | `production`, with children 26-33 | As steps 26-33 | Production board, demo panel |
| P11 | RPL | `delivery`, with children 34-38 | As steps 34-38 | Demo panel |
| P12 | RPL | `activation`, with children 39-44 | As steps 39-44. The PIN carries over, so 41 is `SKIPPED` | Activation panel |
| P13 | RPL | `retireOldCard` | Processor mock: old card `REPLACED` | Card page |
| P14 | RPL | `updateLinkedServicesAndClose` | **Simulated** wallets and automatic payments; fees and audit recorded | Request page |

### 5.9 Reissue

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| I1 | RIS | `openReissue` | Trigger: recovery C11, an operator (fraud team) or a change request | Case page, card page |
| I2 | RIS | `verifyIdentity` | Customer OTP. A recent contact change leads to an operator hold | Request page |
| I3 | RIS | `confirmOldCardState` | Processor mock: if at risk and not yet `BLOCKED`, block first | Request page |
| I4 | RIS | `takeConsent` | Recorded explicit consent (from C11 or the form) | Request page |
| I5 | RIS | `checkEligibilityAndFraud` | Core banking and screening mocks, then operator `ELIGIBILITY_REVIEW` | Operator queue |
| I6 | RIS | `confirmDetails` | From submission; a name or address change is verified by the mock | Request page |
| I7 | RIS | `decideCharges` | Fee by reason (stolen or fraud waived). Undo: reverse | Request page |
| I8 | RIS | `createNewCard` | Processor mock: new number if at risk (number kept for detail changes, by policy); new expiry and security values | Request page |
| I9 | RIS | `linkAndCarryOver` | Processor mock: same account and limits. **Not applicable:** add-on and prepaid balance. **Simulated:** automatic payments | Request page |
| I10 | RIS | `setControls` | Processor mock: safe defaults | Request page |
| I11 | RIS | `production`, with children 26-33 | As steps 26-33 | Production board |
| I12 | RIS | `delivery`, with children 34-38 | As steps 34-38 ("extra care" shown as a recipient check note) | Demo panel |
| I13 | RIS | `activation`, with children 39-44 | As steps 39-44; a new number needs a new PIN | Activation panel |
| I14 | RIS | `closeOldCard` | Processor mock: `CLOSED`. **Simulated** merchant card-update services | Card page |
| I15 | RIS | `closeRequest` | Linked to the originating case | Request page |

### 5.10 Renewal

| ID | Workflow | Step name | Completed by | UI screen |
|---|---|---|---|---|
| N1 | SWP, then RNW | `findExpiringCards` / `renewalFound` | Operator "Run renewal check": the processor lists cards within the lead time. The demo button "Make card near expiry" sets one up. Also schedulable like reconciliation | Operator renewals page |
| N2 | RNW | `checkEligibility` | Core banking and screening mocks (unused-card policy), then operator `ELIGIBILITY_REVIEW` | Operator queue |
| N3 | RNW | `chooseProduct` | Same product. **Not demonstrable:** upgrades | Request page |
| N4 | RNW | `offerToDecline` | Customer `RENEWAL_OFFER`: continue or decline (declined: the card ends at expiry); times out to continue | Customer request page |
| N5 | RNW | `confirmAddress` | Core banking mock | Request page |
| N6 | RNW | `decideCharges` | Fee or waiver | Request page |
| N7 | RNW | `createRenewedCard` | Processor mock: same number, new expiry and chip data | Request page |
| N8 | RNW | `setControls` | Processor mock: current defaults | Request page |
| N9 | RNW | `production`, with children 26-33 | As steps 26-33 | Production board |
| N10 | RNW | `delivery`, with children 34-38 | As steps 34-38 | Demo panel |
| N11 | RNW | `activation`, with children 39-44 | As steps 39-44; the PIN carries over | Activation panel |
| N12 | RNW | `retireOldCard` | Whichever comes first: activation (old card `CLOSED`) or the old card's expiry timer (`EXPIRED`) | Card page |
| N13 | RNW | `followUp` | Reminder timers while undelivered or not activated | Request page |
| N14 | RNW | `updateLinkedServicesAndClose` | **Simulated** wallets and automatic payments | Request page |

### 5.11 Not demonstrable, overall

- Instant branch issuance
- New-customer onboarding
- Other activation and reporting channels: ATM, phone, branch (only the app channel is built)
- The dispute process
- Product upgrades at renewal
- Add-on and prepaid carry-over
- Real HSM, network, wallet and merchant updaters (simulated)
- Daily operations reports beyond the queue and board filters

The regulatory notes appear as text, for example the Key Fact Statement, written rejection reasons and the renewal decline option. They are not compliance logic.

## 6. Conflicts and how each is resolved

Every conflict gets a resolution and is built. None is deferred. The precedence is: prompt, then amendments, then spec. Where that precedence leaves a gap, the decision below is taken and recorded as a new amendment (A13 onwards) in `design-amendments.md`.

| # | Conflict | Sources | Resolution (built in this delivery) |
|---|---|---|---|
| K1 | The brief wants debit and credit, but `CardType` is a form factor (`VIRTUAL`, `PHYSICAL`, `AGENTIC`), and renaming isn't allowed | Prompt and code | New `FundingType { DEBIT, CREDIT }` on a new `PhysicalCardRequest`. `cardType` stays `PHYSICAL`. Virtual's `CardRequest` is untouched (1.1) |
| K2 | The spec's card statuses Produced, Production failed and Returned are not in the prompt's list of four | Spec and prompt | Added as well. The prompt lists what must be added, not what may be; adding values renames nothing (1.4) |
| K3 | The spec says "Dispatched"; the code and A6 say `SHIPPED` | Spec and A6 | `SHIPPED` stays (amendments outrank the spec). The UI label reads "Dispatched (shipped)" |
| K4 | The spec separates request status from card status; today's enum mixes them | Spec and code | New `requestStatus` beside the existing card `status` in progress. `DRAFT` exists only in the browser. `EXPIRED` comes from a pending-customer timeout (1.4) |
| K5 | The prompt's five stop-and-wait milestones; `architecture.md` already uses M5 to M8 | Prompt and docs, overridden by your instruction | One delivery as Milestone 4. The five become build order W0 to W8, and `architecture.md`'s M4 entry is updated to the delivered scope |
| K6 | The heartbeat demo planned for M4 (and relied on by the M3 amendments) isn't in the prompt | Docs and prompt | Built on step 27 (3.1) |
| K7 | Cancelling after the bureau: the spec says refuse, and allow a close or block "through a separate action"; the prompt only names block (recovery) | Spec and prompt | Cancel is refused with `CANNOT_CANCEL`, and the reply and UI offer **"Close this card"**. This is a recovery case with reason `CLOSE_REQUESTED`: C4 closes the card at the processor (allowed from in production, produced, shipped, delivered or active), and the still-running journey is superseded (K10) and ends `CLOSED`, with the fee policy applied. "Close" is added to the card page as well |
| K8 | Separation of duties needs an identity, but there is no login | Prompt and spec | Staff-assisted channels (branch, phone, staff) require `raisedBy`. Operators act under the top bar's "Acting as" name. The validator refuses `SELF_APPROVAL_NOT_ALLOWED` and records the reviewer on every decision. This is labelled as a demo honour system in the UI and an amendment |
| K9 | No sensitive data in history, but OTP verification as an activity would put the code there | Prompt and design | The API checks the OTP with the OTP mock. The workflow receives only `{verified, attemptsLeft}` through an update with an idempotent update ID. The card-number scan also checks that no 6-digit demo OTP appears in history (1.7) |
| K10 | Recovery, or close, on a card whose journey is still running (for example "not received" while in transit, or close during production) | Spec and design | The recovery workflow signals `cardSuperseded` to the running journey (3.1). The journey stops at its next wait, compensates what policy says (fee), and ends `CLOSED`, reason `SUPERSEDED_BY_RECOVERY`. The processor's state machine refuses any later write to that card |
| K11 | The prompt allows local tracking for the queue, but bank-started renewals, ATM-capture cases and two-browser demos can't be seen that way; the list endpoint is planned for M7 | Prompt and docs | Small list endpoint from visibility plus three search attributes, pulled forward. Local tracking stays as a fallback. `frontend-context.md` gap table and M7 entry updated |
| K12 | "API refuses `VIRTUAL`" versus "keep `VirtualCardWorkflow` and its tests". The current `run-scenarios` tc01 to tc31 and the virtual e2e all create virtual cards through the API, so they would fail | Prompt and repo | New setting `issuance.card-types.virtual-enabled`, **default false**: the API refuses with `UNSUPPORTED_CARD_TYPE`. The scenario runner starts its own API with it **true**, so all 31 virtual scenarios keep guarding the shared engine, and the physical scenarios run in the same run. The UI's virtual e2e is rewritten for physical. Turning virtual back on later means flipping the setting |
| K13 | `ReissueController` hard-codes virtual; the prompt asks for physical reissue | Prompt and code | The endpoint reads the old card's type from the processor. Physical starts `PhysicalReissueWorkflow`. Virtual (flag on) keeps the frozen `ReissueWorkflow`; flag off gives `UNSUPPORTED_CARD_TYPE` |
| K14 | The prompt says renewal starts from an operator button; the spec says "run regularly" (N1) | Prompt and spec | Both: the button triggers the sweep, and a paused Temporal Schedule exists for regular runs (3.1) |
| K15 | Reconciliation's mismatch rules assume issuance status is final, but the processor now changes card state after issuance | Prompt and code | New rules (1.10). Lifecycle states after a completed journey are expected. A usable card after a rejected or cancelled request is a mismatch. Production counts are on the production board |
| K16 | The mock orphan card for reconciliation uses `VIRTUAL_STANDARD` | Code | The orphan becomes `PHYSICAL_DEBIT_STANDARD`. The virtual scenario (flag on) still passes, because reconciliation doesn't check the product |
| K17 | The spec allows PIN carry-over and number policy ("if the bank's setup supports it", "policy decides for detail changes") | Spec | `JourneyPolicy.pinCarryOver = true` (replacement and renewal keep the number and PIN). Reissue: at-risk reasons get a new number and a new PIN; detail-change reissue keeps the number. Both are settings |
| K18 | The spec covers prepaid, add-on, corporate and co-branded cards; the prompt says debit and credit only | Spec header and prompt | Out of scope. I9's add-on and prepaid carry-over is shown as "not applicable" |
| K19 | The A4 durable idempotency table is due in M7, so a reused key after retention could start a second physical card | Amendments | Contained by the step-10 open-application register and the processor's creation-key check. Written up as a known limitation until M7 (3.4) |

## 7. Decisions taken

The four open questions from the first draft are now decided, following the recommendations, so nothing blocks the build:

- the list endpoint is added (K11)
- the three extra card statuses are added (K2)
- the API verifies the OTP (K9)
- one Milestone 4 delivery (K5)

Tell me if you want any of them reversed before I start.

## 8. What differs from the plan

| Planned | Built | Why |
|---|---|---|
| Fee charged at step 19 and shown everywhere | Issue fee 499.00, replacement fee 199.00, waived by reason | Amounts are the bank's policy; these are demo settings in `JourneyPolicy` |
| Step 10: one open application per account and product | Per customer, account and product | Otherwise the default `account-1` would make two customers' demo requests collide |
| Production counts inside the reconciliation report | On the production board | The report compares card status; the counts come from the bureau |
| `activationHold` option | Not built | It is needed only by agentic cards (M5) |
| Retry count for "Retries exhausted" in progress | Attempt numbers for repeated steps (remake, redispatch, OTP) only | Activity retry counts stay in the Temporal Web UI until M7 |
| Non-activation and credit OTP consent shown live | Covered by time-skipping tests; live by lowering `ACTIVATION_WINDOW_SECONDS` | The default window is 10 minutes, so a presenter has time |
| P2 and I2 ask for an OTP every time | A request started from a case is recorded as `VERIFIED_IN_CASE` | The customer already acted in the case |
