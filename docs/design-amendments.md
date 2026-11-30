# Design amendments

Changes to *Temporal Card Issuance: Reference Implementation (Java + React)*, dated Nov 24, 2026.
Where this file and the reference document disagree, this file wins.

## Correctness

| ID | Section | Problem | Amended rule | Applies from |
|---|---|---|---|---|
| A1 | 7 | The reused virtual flow activates an agentic card before its mandate exists, so it is briefly usable with no spend rules. | The virtual flow takes an `activationHold` option. Agentic issuance creates the card inactive, publishes the mandate, then activates. | M5 |
| A2 | 7, 9 | The point-of-no-return marker is set after bureau submission succeeds. A timed-out call may have placed the order with no marker. | Set the marker **before** calling `submitToBureau`. Cancellation is refused from then on. | M4 |
| A3 | 7, 9 | Compensation registered after success misses a step whose call timed out but took effect. | Register each compensation **before** its activity call. Compensations already tolerate a step that never completed. | M2 |
| A4 | 12 | Workflow ID reuse protection ends when retention deletes the closed run, so an old key could issue a second card. | Store idempotency keys and request hashes in a durable API-owned table that outlives retention. It holds no card status. | M7 |
| A5 | 8, 12 | A callback can arrive before the workflow records the card ID, and visibility is eventually consistent. | Callbacks carry the business request ID, and the API derives the workflow ID from tenant and request ID. Never route through a visibility lookup. | M3 |
| A6 | 5, 7 | No state describes a delivered card awaiting activation. | Add `DELIVERED`. The path becomes Shipped, Delivered, then Active, or Blocked if the activation window expires. | M4 |
| A7 | 7, 8 | Cancellation is listed as a signal, but the caller must be told when it is refused. | Cancellation is an **update** with a validator. | M3 |

## Structure

| ID | Section | Problem | Amended rule | Applies from |
|---|---|---|---|---|
| A8 | 4, 6 | Activity interfaces share a module with implementations, so workflows would inherit port dependencies. | New `activities-api` module holds interfaces and commands, and depends only on `contracts`. | M1 |
| A9 | 4, 7 | `engine-core` cannot call activities, so it cannot hold concrete steps. | `engine-core` holds the generic step model. Concrete steps live in `workflows`. | M2 |
| A10 | 17 | M3 needs a webhook endpoint and M2 needs search attributes, but both were scheduled for M7. | `api-app` exists from M1 and gains webhook endpoints in M3. Search attributes are registered in M2. M7 completes the API and adds the UI. | M1 |

## Tests and demonstrations

| ID | Section | Problem | Amended rule | Applies from |
|---|---|---|---|---|
| A11 | 6, 15 | A plain 13 to 19 digit match flags millisecond timestamps. | The data-leak scanner also requires a valid Luhn check digit, and scans payloads before encryption. Refined in M4: a 13-digit epoch-millisecond time (2001 to 2100) and digits inside a UUID are not card numbers, because about one in ten passes Luhn by chance. | M1 |
| A12 | 11, 14 | Activities waiting in retry backoff hold no worker slot, so failing calls alone may not raise queue latency. | The noisy-tenant demo uses slow failing calls and enough load to fill tenant A's worker slots. | M8 |

## Physical cards (Milestone 4)

| ID | Problem | Rule |
|---|---|---|
| A13 | `CardType` is a form factor, but debit and credit are needed. | `FundingType` (`DEBIT`, `CREDIT`) on a new `PhysicalCardRequest`. `CardType` is unchanged. |
| A14 | One enum mixed the request's status with the card's. | `RequestStatus` is separate. Progress entries carry the spec step ID, stage, attempt, who is awaited and a short note. |
| A15 | The specification's card states were missing. | Added `TEMP_LOCKED`, `REPLACED`, `EXPIRED`, `CLOSED`, `PRODUCED`, `PRODUCTION_FAILED` and `RETURNED`. `SHIPPED` is the specification's Dispatched, and `BLOCKED` is Hotlisted. |
| A16 | Partner callbacks must find the journey without a lookup (A5). | Every physical journey runs as `card-{tenant}-{requestId}`. A case is `case-{tenant}-{caseId}`. |
| A17 | A finished issuance workflow can't show later changes, and there is no card service yet. | **Temporary:** the mock processor owns current card state and refuses invalid moves with `INVALID_CARD_STATE`. The API reads it. A card service replaces it. |
| A18 | Checking an OTP in an activity would put the code in history. | The API checks it with the OTP service and sends the workflow only the result. Clients can't send that result themselves. The PIN never leaves the browser. |
| A19 | A problem can be reported for a card whose journey is still running. | The case signals `cardSuperseded`. Before activation the journey undoes itself and ends `CLOSED`. After it, nothing is undone. |
| A20 | The old reissue workflow is built around a virtual card. | `PhysicalReissueWorkflow`, `CardReplacementWorkflow` and `CardRenewalWorkflow` replace it for physical cards. `ReissueWorkflow` is frozen and kept for virtual cards. |
| A21 | Workflow code will change while requests are running. | After Milestone 4 is merged, a change to the order of commands goes behind `Workflow.getVersion`, adds a recorded history and keeps the old one. Recorded histories replay on every build. Messages only gain optional fields, and the API and worker share `PlatformDataConverter`, because Temporal's default refuses unknown fields. |
| A22 | Separation of duties needs an identity, and there is no login. | Staff-assisted requests carry `raisedBy`, and the validator refuses that name's approval. An honour system until authentication exists. |
| A23 | Bank-started renewals and ATM cases can't be found by a browser that didn't create them. | `GET /v1/card-requests` lists them from visibility, with the search attributes `Journey`, `PendingActor` and `CustomerRef`. Pulled forward from M7. Never used to route callbacks. |
| A24 | Virtual cards must be refused, but their scenarios guard the shared engine. | `issuance.card-types.virtual-enabled`, false by default. The scenario runner sets it to true. |
| A25 | The project rule keeps the card number out of API replies, but a card has to be recognisable. | The processor returns the last four digits (`last4`) with a card's state, as card receipts do. The number, its range and any CVV never leave it. `last4` is read by the API only: it is not in `CardInfo`, so it never reaches workflow history. Numbers come from a range per product and are unique (step 20). The name on the card design is made up in the UI from the customer reference. |

## Temporary behaviour until a later milestone

| Behaviour now | Final behaviour | Replaced in |
|---|---|---|
| Products and the spend limit cap are fixed in code. Only the confirmation timeout comes from tenant settings. | All tenant configuration is passed as workflow input. | M6 |
| Retry attempt counts appear only in the Temporal Web UI. | The progress view also shows them. | M7 |
| The mock processor owns physical card state (A17). | The card service owns it. | When the card service exists |
| Physical products and the maximum credit limit are fixed in `PhysicalCardActivitiesImpl`. Waits, fees and limits on attempts come from tenant settings (`JourneyPolicy`). | All come from tenant configuration. | M6 |
| Each request is its own production batch of one card. | Batches with cut-off times. | Not planned yet |
| Platform records for reconciliation come from Temporal visibility (each workflow's `CardId` and `CardStatus`). | They come from the card service, which owns card status. | When the card service exists |
| Reconciliation compares every card, not only one day's records. | The processor returns daily records for the business date. | When the processor supports it |
| `OFFLINE` mock mode returns 503 rather than refusing connections. | Unchanged. Both are classed as technical failures. | - |

Milestone 3 replaced the three Milestone 2 temporary behaviours: retries running out now parks for an operator, KYC "needs review" waits for a decision, and the processor confirmation wait is a signal raced against a timer.

## Milestone 3 scope

The original section 17 order is kept, except that two items move earlier so Milestone 3 covers every Temporal pattern without the physical card:

- **Reconciliation, schedule and heartbeats** (from M8). The heartbeating activity shows resume-after-crash, which the design otherwise demonstrates with physical card personalization in M4.
- **Reissue for virtual cards** (from M4). Physical reissue follows with the physical card.

## Implementation notes

- With `continueWithError`, the Java SDK `Saga` runs every compensation but does not report a failed one. `StepRunner` tracks compensation failures itself and ends the request `UNDER_REVIEW` with `COMPENSATION_FAILED`.
- An accepted cancel always takes effect, even if it raced a step. The workflow checks for it after each step, including after activation, and only then marks the point of no return.
- The SDK sends at most one heartbeat per 80% of the heartbeat timeout (4 of 5 seconds). A resumed reconciliation can therefore re-read up to about 4 seconds of pages, which is safe because reads have no side effects.
- Webhook routing uses the request ID carried in the callback (A5), so a callback that arrives before the workflow records the card ID is kept and applied when the wait starts.
- Operator decisions and cancellation accept an optional `Idempotency-Key`, which becomes the Temporal update ID. An update that times out with `503` may still be applied once a worker is back, so a retry with the same key returns the original result instead of `409 NO_REVIEW_PENDING`.
- Reconciliation heartbeats before and after loading platform records, as well as after each page. The first heartbeat uses the SDK's immediate send, so page progress reaches Temporal up to 4 seconds later.
- Known limitation (virtual only): reissuing the same virtual card twice with different keys issues two replacements. For physical cards the processor refuses a second replacement.
- Known limitation until A4: a request key reused after retention deletes the closed run could start a second card. The open-application check (step 10) and the processor's creation key contain it only while the first is open.
- Signalling a finished workflow from a workflow fails with an `ApplicationFailure` of type `..._EXTERNAL_WORKFLOW_EXECUTION_NOT_FOUND`, not only `SignalExternalWorkflowException`. Recovery catches both.
- Mock event IDs use letters only. About 2% of random UUIDs hold 13 or more digits, which the API's card-number guard refuses with `400`, so the event would be lost.

## Platform versions

Section 2 specified Java 21 and Spring Boot 3.x. The project now uses the latest stable release of each tool and direct dependency (decided Nov 24, 2026).

| Item | Design | Now |
|---|---|---|
| Java | 21 | 25 (Temurin 25.0.5.1, LTS) |
| Spring Boot | 3.x | 4.2.0 |
| Maven | not specified | 3.10.2 (Maven 4 has no final release yet) |
| Temporal SDK and starter | not specified | 1.41.1 |
| Temporal CLI | not specified | 1.10.1 |

Libraries that Spring Boot manages, such as JUnit, Logback and Jackson, follow the Boot 4.2.0 BOM rather than their own newest releases, so they stay a combination Spring has tested together.

The Temporal Spring Boot starter is built against Spring Boot 2.7 and does not state Spring Boot 4 support. Each upgrade of either must pass the live scenario suite, not only the unit tests, because the unit tests do not load Spring.
