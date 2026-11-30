# Backend context for the frontend

Everything a frontend needs from the card issuance backend as it stands after Milestone 4. For how the backend works inside, see `docs/architecture.md` in the backend repo. To run it, see its `README.md`.

## 1. What the backend does

Banks (tenants) issue **physical debit and credit cards**. Each request runs as a Temporal workflow, from the submitted form to the first purchase (47 steps). Cards can then be recovered, replaced, reissued and renewed. A request **parks** whenever the operator or the customer must act, and everything is answered through the API.

Virtual cards are switched off: `POST /v1/card-requests` answers `400 UNSUPPORTED_CARD_TYPE` unless the API runs with `VIRTUAL_CARDS_ENABLED=true`. Their endpoints and progress shape are unchanged and described where they differ. Agentic cards aren't built.

## 2. Running the backend for frontend work

```bat
infra\scripts\restart-all.cmd
```

| Service | Address | Frontend use |
|---|---|---|
| API | http://localhost:8080 | Everything the UI does |
| Mock admin | http://localhost:8091/mock-admin | Demo controls only: inject failures, change callback behaviour, list processor cards |
| Temporal Web UI | http://localhost:8233 | Optional deep links, such as `http://localhost:8233/namespaces/default/workflows/{workflowId}` |

## 3. Things to know before calling the API

- **CORS isn't enabled.** The API sends no `Access-Control-Allow-Origin` header, so a browser page on another port (such as a Vite dev server on 5173) can't call it directly. Use the dev server's proxy, which needs no backend change:

  ```js
  // vite.config.js
  export default {
    server: {
      proxy: {
        '/v1': 'http://localhost:8080',
        '/mock-admin': 'http://localhost:8091',
      },
    },
  };
  ```

  The mocks listen on `127.0.0.1` only.
- **There's no login.** Every call except `/v1/hello` and the webhook must send `X-Tenant-Id`, either `bank-a` or `bank-b`. Treat the tenant as a selector in the UI for now.
- **There's one list endpoint,** `GET /v1/card-requests`, read from Temporal visibility. It is eventually consistent, so a new request can take a second to appear. It returns references and statuses only.
- **The client chooses the request ID.** The `Idempotency-Key` header *is* the request ID. Generate one per new request, for example `crypto.randomUUID()`. It may be 1 to 64 characters of letters, digits, `_` and `-` (48 for physical journeys and cases). It must not hold 13 or more digits in a run, which about 2% of random UUIDs do, so draw again until it is safe. Sending the same key again returns the existing request instead of creating a second.
- **Progress is polled.** There are no websockets or server-sent events. Poll `GET` about once a second until `finished` is `true`.
- **Closed requests disappear after 24 hours,** because Temporal's retention period then deletes them. A `GET` then returns `404`.
- **Never show or accept card numbers.** The API refuses references and reasons that contain a long run of digits.

## 4. Endpoints

Base URL `http://localhost:8080`. Request bodies are JSON with `Content-Type: application/json`. Errors are always `{"code": "SOME_CODE"}`. A `503` also carries `Retry-After: 5`, meaning try again shortly.

### Issue a physical card

`POST /v1/card-requests`. Headers: `X-Tenant-Id`, `Idempotency-Key` (required, at most 48 characters).

```json
{
  "cardType": "PHYSICAL", "fundingType": "CREDIT", "productCode": "PHYSICAL_CREDIT_STANDARD",
  "customerRef": "customer-1", "accountRef": "account-1",
  "channel": "APP", "raisedBy": null,
  "nameRef": "name-1", "addressRef": "address-1", "deliveryMethod": "COURIER",
  "incomeBand": "HIGH", "requestedLimitMinor": 300000, "documentRefs": ["income-1"],
  "disclosureVersion": "KFS_2026_11", "consentGiven": true, "consentVersion": "CONSENT_2026_11",
  "decisionMode": "ASK", "demoPaceSeconds": 0
}
```

| Field | Rule |
|---|---|
| `fundingType`, `productCode` | `DEBIT` or `CREDIT`, with `PHYSICAL_DEBIT_STANDARD`, `..._PREMIUM`, `PHYSICAL_CREDIT_STANDARD` or `..._PREMIUM` |
| `channel`, `raisedBy` | `APP` or `NET_BANKING`; or `BRANCH`, `PHONE` or `STAFF`, which need `raisedBy` (the others must not have it) |
| `nameRef`, `addressRef` | References, never the values |
| `deliveryMethod` | `COURIER` (default), `POST` or `BRANCH` |
| `incomeBand`, `requestedLimitMinor` | Credit only, required: `HIGH`, `MEDIUM`, `LOW` or `NONE`. Above 5,000,000 is rejected by the workflow. |
| `documentRefs` | At most 5. Credit without one parks with `MORE_INFO`. |
| `consentGiven` | Must be `true`, otherwise `CONSENT_REQUIRED` |
| `decisionMode`, `demoPaceSeconds` | `ASK` or `AUTOMATIC`; 0, 1 or 3 |

| Reply | Body |
|---|---|
| `201` | `{"requestId": "<key>", "status": "REQUESTED", "journey": "ISSUE"}` |
| `200` | Same key sent again: the existing request's progress |
| `400` | `UNKNOWN_TENANT`, `INVALID_REQUEST`, `UNSUPPORTED_CARD_TYPE`, `CONSENT_REQUIRED` |
| `503` | `ENGINE_UNAVAILABLE` |

Words in references steer the test partners: `review` or `reject` (KYC), `match` (sanctions), `recentchange` (fraud) in the customer; `frozen` or `dormant` in the account.

### List requests and cases

`GET /v1/card-requests?journey=&pendingActor=&customerRef=&open=true`. Every filter is optional. `journey` is `ISSUE`, `REPLACE`, `REISSUE`, `RENEW` or `RECOVERY`; `pendingActor` is `OPERATOR` or `CUSTOMER`. Newest first, at most 200.

```json
{ "items": [ { "requestId": "...", "journey": "ISSUE", "cardStatus": "CREATED", "pendingActor": "OPERATOR", "customerRef": "customer-1",
  "cardId": null, "workflowType": "PhysicalCardWorkflow", "running": true, "startedAtMillis": 0, "closedAtMillis": null } ], "retentionHours": 24 }
```

### Cards

| Call | Purpose |
|---|---|
| `GET /v1/cards/{cardId}` | Current state: `status`, `pinState`, `controls`, `expiresAtMillis`, `used`, `replaces`, `replacedBy`, `originRequestId`, `last4` (text, so leading zeros stay) and references. Never the full card number or a CVV (A25). Temporary (A17). |
| `GET /v1/cards?customerRef=` | `{"cards": [...]}` |
| `POST /v1/cards/{cardId}/problems` | Opens a case. The key is the case ID. Body: `{"reason", "channel", "decisionMode", "demoPaceSeconds"}`. Reasons: `MISPLACED`, `LOST`, `STOLEN`, `FRAUD`, `FORGOT_PIN`, `PIN_ATTEMPTS_EXCEEDED`, `DAMAGED`, `NOT_RECEIVED`, `CLOSE_REQUESTED` |
| `POST /v1/cards/{cardId}/replacement` | Body: `{"reason": "DAMAGED" or "FAULTY", "stillHeld", "addressRef", "addressChanged", "deliveryMethod", "consentGiven": true, "consentVersion", "raisedBy", "decisionMode", "demoPaceSeconds"}` |
| `POST /v1/cards/{cardId}/reissue` | Body: `{"reason": "LOST", "STOLEN", "FRAUD", "NOT_RECEIVED" or "DETAILS_CHANGED", "consentGiven": true, ...}` as above |

All three answer `201 {"requestId", "journey", "oldCardId", "status"}`, or `200` with progress for a reused key, `400` (`INVALID_REQUEST`, `CONSENT_REQUIRED`, `UNSUPPORTED_CARD_TYPE`), `404 CARD_NOT_FOUND`, or `503 PARTNER_UNAVAILABLE`. A replacement, reissue or renewal is read at `/v1/card-requests/{id}`, a case at `/v1/cases/{id}`.

### Cases

`GET /v1/cases/{id}`, `POST /v1/cases/{id}/approvals` and `POST /v1/cases/{id}/otp` work like the card request calls. When a case starts a new card, `facts.nextRequestId` and `facts.nextJourney` say where to follow it.

### One-time password

`POST /v1/card-requests/{id}/otp` or `/v1/cases/{id}/otp`, body `{"code": "246810"}`, while `pendingReview.kind` is `OTP_ENTRY`. Replies: `200 {"verified", "attemptsLeft", "locked"}`, `409 NO_OTP_PENDING`, `400`, `503`. **Send the code nowhere else.** A PIN is never sent at all: check it in the browser, discard it, and send the action `PIN_SET`.

### Renewals

| Call | Reply |
|---|---|
| `POST /v1/renewals/check` with an `Idempotency-Key`, body `{"decisionMode", "demoPaceSeconds"}` | `201` or `200 {"runId", "status", "scheduleId"}` |
| `GET /v1/renewals/{runId}` | Progress. `facts.found`, `facts.started`, `facts.alreadyRenewing`, `facts.renewalRequests` |
| `POST /v1/renewals/schedule/trigger` | `202`, runs the paused schedule once |

### Read a request's progress

`GET /v1/card-requests/{requestId}`. Header: `X-Tenant-Id`.

| Reply | Meaning |
|---|---|
| `200` | Progress (section 5) |
| `404 NOT_FOUND` | No such request for this tenant, or it was deleted after retention |
| `503 PROGRESS_UNAVAILABLE` | The worker is down. Keep polling, because the request continues when it returns. |
| `500 WORKFLOW_FAILED` | A backend defect. Shouldn't happen. |

### Decide on a parked request

`POST /v1/card-requests/{requestId}/approvals`. Headers: `X-Tenant-Id`, and optionally `Idempotency-Key` (recommended, so a retried click is safe).

```json
{ "action": "REJECT", "reviewer": "ops-1", "role": "OPERATOR", "reasonCode": "KYC_INCOMPLETE" }
```

| Field | Rule |
|---|---|
| `action` | One of `pendingReview.allowedActions` |
| `role` | `OPERATOR` (default) or `CUSTOMER`, matching `pendingReview.actor` |
| `reviewer` | The operator's name, or the customer reference |
| `reasonCode` | Required for `REJECT` when `pendingReview.rejectReasons` isn't empty; one of those |
| `limitMinor` | Required for `OFFER_LOWER_LIMIT`, optional for `APPROVE_LIMIT` |
| `controls` | For `SAVE`: comma-separated `DOMESTIC_ATM`, `DOMESTIC_POS`, `ONLINE`, `INTERNATIONAL`, `CONTACTLESS` |

| `pendingReview.kind` | Actor | Actions |
|---|---|---|
| `KYC_REVIEW` | Operator | `APPROVE`, `REJECT` |
| `SANCTIONS_REVIEW` | Operator | `CLEAR`, `REJECT` |
| `FRAUD_REVIEW`, `FRAUD_HOLD` | Operator | `CLEAR`, `HOLD` (not on a hold), `REJECT` |
| `CREDIT_DECISION` | Operator | `APPROVE_LIMIT`, `OFFER_LOWER_LIMIT`, `REJECT` |
| `LIMIT_OFFER` | Customer | `ACCEPT`, `DECLINE` |
| `FINAL_DECISION` | Operator | `APPROVE`, `REJECT`, `REQUEST_INFO` |
| `MORE_INFO` | Customer | `PROVIDE_INFO` |
| `ELIGIBILITY_REVIEW` | Operator | `APPROVE`, `REJECT` |
| `RETRIES_EXHAUSTED`, `BUREAU_REJECTED`, `PRODUCTION_FAILING`, `OTP_LOCKED` | Operator | `RETRY`, `CANCEL` |
| `ACTIVATION` | Customer | `START` |
| `OTP_ENTRY` | API | Use the OTP endpoint |
| `PIN_ENTRY` | Customer | `PIN_SET` |
| `CONTROLS` | Customer | `SAVE`, `SKIP` |
| `CREDIT_OTP_CONSENT` | Customer | `CONSENT`, `DECLINE` |
| `RENEWAL_OFFER` | Customer | `CONTINUE`, `DECLINE` |
| `CASE_TRANSACTIONS` | Customer | `ALL_MINE`, `REPORT_UNKNOWN` |
| `CASE_FOUND` | Customer | `FOUND`, `NOT_FOUND` |
| `CASE_CAPTURED` | Operator | `RETURN_TO_CUSTOMER`, `DESTROY` |
| `CASE_NEXT` | Customer | `NOTHING`, and `REPLACEMENT` or `REISSUE` |
| `CONFIRMATION_TIMEOUT` (virtual) | Operator | `APPROVE`, `REJECT` |

| Reply | Body |
|---|---|
| `200` | `{"kind": "KYC_REVIEW", "action": "REJECT"}` |
| `400 INVALID_REQUEST`, `403 ROLE_NOT_ALLOWED` | Bad input, or a client speaking as the API |
| `404 NOT_FOUND` | No such request |
| `409` | `NO_REVIEW_PENDING`, `ACTION_NOT_ALLOWED`, `ROLE_NOT_ALLOWED`, `REASON_REQUIRED`, `LIMIT_REQUIRED`, `SELF_APPROVAL_NOT_ALLOWED`, `ALREADY_FINISHED` |
| `503` | `WORKER_UNAVAILABLE` or `ENGINE_UNAVAILABLE`. The decision may still be applied later. Retry with the same `Idempotency-Key`. |

### Cancel a request

`POST /v1/card-requests/{requestId}/cancel`. Headers: `X-Tenant-Id`, and optionally `Idempotency-Key`. Body optional: `{"reason": "customer-request"}`, up to 200 characters with no card-number-like digits.

| Reply | Body |
|---|---|
| `200` | `{"accepted": true}`. The request ends `CANCELLED` shortly after, and any completed steps are undone |
| `409` | `CANNOT_CANCEL` (physical: the order is with the bureau, so offer closing or blocking the card; virtual: already active), `ALREADY_FINISHED` |
| others | Same as approvals |

### Reissue a virtual card (only with virtual cards switched on)

`POST /v1/cards/{cardId}/reissue`. Headers: `X-Tenant-Id`, `Idempotency-Key` (required, at most 60 characters).

```json
{
  "reason": "STOLEN",
  "productCode": "VIRTUAL_STANDARD",
  "customerRef": "customer-1",
  "accountRef": "account-1",
  "spendLimitMinor": 50000
}
```

`reason` is `LOST`, `STOLEN`, `DAMAGED` or `EXPIRED`. Lost and stolen cards are blocked first. `cardId` is the old card's ID from a progress response's `card.cardId`.

| Reply | Body |
|---|---|
| `201` | `{"requestId": "<key>", "oldCardId": "...", "newCardRequestId": "<key>-new", "status": "REQUESTED"}` |
| `200` | Same key again: the existing reissue's progress |
| `400` | `UNKNOWN_TENANT`, `INVALID_REQUEST` |

Track it with `GET /v1/reissues/{requestId}`, which returns the same progress shape as section 5. Its `card` is the **new** card. The replacement is an ordinary card request, so `GET /v1/card-requests/{newCardRequestId}` shows its detailed steps, and it can park for review like any other request. An unknown old card ends `REJECTED` with `CARD_NOT_FOUND`.

### Reconciliation

| Call | Headers and body | Reply |
|---|---|---|
| `POST /v1/reconciliations` | `X-Tenant-Id`, `Idempotency-Key` (required). Body optional: `{"pageSize": 50}` (1 to 500) | `201 {"runId": "<key>", "status": "RUNNING"}`, or `200 {"runId", "status": "ALREADY_STARTED"}` for a reused key |
| `GET /v1/reconciliations/{runId}` | `X-Tenant-Id` | `200 {"status": "RUNNING"}`, `200 {"status": "COMPLETED", "report": {...}}`, `200 {"status": "FAILED"}`, `404`, or `503 RESULT_UNAVAILABLE` (ask again) |
| `POST /v1/reconciliations/schedule/trigger` | `X-Tenant-Id` | `202 {"scheduleId": "recon-bank-a", "result": "TRIGGERED"}`, or `503 SCHEDULE_UNAVAILABLE` |

A triggered nightly run has a generated ID, so its result can't be fetched through this API. View it in the Temporal Web UI instead.

Report shape:

```json
{
  "tenantId": "bank-a",
  "businessDate": "2026-11-23",
  "processorCards": 12,
  "platformCards": 11,
  "pagesRead": 1,
  "discrepancyCount": 1,
  "discrepancies": [
    { "cardId": "card_ABC...", "type": "UNKNOWN_TO_PLATFORM", "processorStatus": "ACTIVE", "platformStatus": null }
  ]
}
```

`type` is `UNKNOWN_TO_PLATFORM`, `MISSING_AT_PROCESSOR` or `STATUS_MISMATCH`. At most 50 discrepancies are listed, and `discrepancyCount` is the full total.

### Not for the UI

- `POST /v1/webhooks/processor` and `POST /v1/webhooks/partner` are for the partners only.
- `POST /v1/hello` is the Milestone 1 sample.

## 5. The progress object

Returned by `GET /v1/card-requests/{id}`, `/v1/cases/{id}` and `/v1/renewals/{id}` (and `/v1/reissues/{id}` for virtual cards).

**Physical journeys add:**

| Field | Meaning |
|---|---|
| `requestStatus` | `RECEIVED`, `IN_CHECKS`, `PENDING_CUSTOMER`, `IN_REVIEW`, `APPROVED`, then `COMPLETED`, `REJECTED`, `EXPIRED` or `CANCELLED`. `status` stays the card's. |
| `journey` | `ISSUE`, `REPLACE`, `REISSUE`, `RENEW`, `RECOVERY` or `RENEWAL_SWEEP` |
| `facts` | Small, safe values: `customerRef`, `fundingType`, `requestedLimitMinor`, `approvedLimitMinor`, `offeredLimitMinor`, `feeMinor`, `trackingRef`, `oldCardId`, `newCardId`, `nextRequestId`, `rejectionReason`, `otpAttemptsLeft`, ... |
| `steps[].specId`, `stage`, `parentSpecId` | The specification step, its stage (`REQUEST`, `CHECKS`, `CREATION`, `PRODUCTION`, `DELIVERY`, `ACTIVATION`, `CHANGE`, `CASE`, `SWEEP`, `UNDO`), and the journey step it belongs to |
| `steps[].attempt`, `waitingOn`, `note` | Attempt number; `CUSTOMER`, `OPERATOR`, `BUREAU`, `COURIER` or `SYSTEM`; a short code |
| `steps[].state` | Also `SKIPPED`: not needed for this request |
| `pendingReview.actor`, `allowedActions`, `recommendation`, `rejectReasons`, `deadlineMillis` | Who decides, what they may do, what the check found, accepted reasons, and when the wait ends |

A virtual card's progress, real output:

```json
{
  "status": "ACTIVE",
  "reasonCode": null,
  "card": { "cardId": "card_DKTARDVJLMJEYJGHTQTA", "token": "tok_TJNXYYCDFEESCZGYDQXXBLSK" },
  "steps": [
    { "name": "validateRequest", "state": "DONE", "lastErrorCode": null, "startedAtMillis": 1795533588917, "finishedAtMillis": 1795533588974 },
    { "name": "runKyc", "state": "DONE", "lastErrorCode": null, "startedAtMillis": 1795533588974, "finishedAtMillis": 1795533589028 },
    { "name": "createCard", "state": "DONE", "lastErrorCode": null, "startedAtMillis": 1795533589028, "finishedAtMillis": 1795533589079 },
    { "name": "awaitConfirmation", "state": "DONE", "lastErrorCode": null, "startedAtMillis": 1795533589079, "finishedAtMillis": 1795533589282 },
    { "name": "setLimits", "state": "DONE", "lastErrorCode": null, "startedAtMillis": 1795533589282, "finishedAtMillis": 1795533589328 },
    { "name": "activateCard", "state": "DONE", "lastErrorCode": null, "startedAtMillis": 1795533589328, "finishedAtMillis": 1795533589370 },
    { "name": "sendNotification", "state": "DONE", "lastErrorCode": null, "startedAtMillis": 1795533589370, "finishedAtMillis": 1795533589426 }
  ],
  "pendingReview": null,
  "finished": true
}
```

| Field | Meaning |
|---|---|
| `status` | Current card status (below) |
| `reasonCode` | Why it ended or is waiting, such as `KYC_REJECTED`. `null` when all is well |
| `card` | `null` until the card is created. Show the ID, and never expect a card number |
| `steps` | Every planned step from the start, in order, so you can draw a timeline. Undo steps are appended at the end if a rollback happens |
| `pendingReview` | `null`, or `{"kind", "step", "reasonCode", "sinceMillis"}` when an operator must act |
| `finished` | `true` once the request is final. Stop polling. |

Times are epoch milliseconds. A null in either time means not started or not finished.

If the worker is down but the request had already finished, the API still answers with the final `status`, `reasonCode` and `card`, but `steps` is empty.

### Values

**Card `status`:**

| Value | Meaning | Final? |
|---|---|---|
| `REQUESTED` | Accepted, validating | no |
| `KYC_PASSED` | Identity checks passed | no |
| `CREATED` | Card exists, not yet active | no |
| `UNDER_REVIEW` | Waiting for an operator (`pendingReview` is set), or final with `COMPENSATION_FAILED` or `REPLACEMENT_FAILED` | depends on `finished` |
| `ACTIVE` | Card is usable | yes |
| `REJECTED` | Refused | yes |
| `CANCELLED` | Cancelled | yes |

Physical cards also use `PERSONALIZED`, `IN_PRODUCTION`, `PRODUCTION_FAILED`, `PRODUCED`, `SHIPPED` (dispatched), `RETURNED`, `DELIVERED`, `TEMP_LOCKED`, `BLOCKED` (hotlisted, never unblocked), `REPLACED`, `EXPIRED` and `CLOSED`.

**Step `name`:**

| Name | Meaning |
|---|---|
| `validateRequest`, `runKyc`, `createCard`, `awaitConfirmation`, `setLimits`, `activateCard`, `sendNotification` | Issuance steps |
| `cancelCard`, `resetLimits`, `deactivateCard` | Undo steps, appended only during a rollback |
| `blockOldCard`, `issueNewCard`, `linkCards` | Reissue steps. `blockOldCard` only for lost or stolen |

**Step `state`:**

| Value | Meaning |
|---|---|
| `PENDING` | Not started |
| `RUNNING` | Running, possibly retrying |
| `WAITING` | Waiting for the processor's confirmation |
| `PARKED` | Waiting for an operator |
| `DONE` | Done |
| `FAILED` | Failed. See `lastErrorCode` |
| `COMPENSATING`, `COMPENSATED` | Undo step running, done |

A failed `sendNotification` doesn't affect the card, which stays `ACTIVE`.

**`reasonCode` values:**

| Code | Meaning |
|---|---|
| `INVALID_REQUEST`, `INVALID_PRODUCT`, `LIMIT_EXCEEDS_POLICY` | Validation failed |
| `KYC_REJECTED` | KYC refused |
| `KYC_NEEDS_REVIEW`, `CONFIRMATION_TIMEOUT`, `RETRIES_EXHAUSTED` | Parked (also in `pendingReview.reasonCode`) |
| `REJECTED_BY_REVIEWER` | An operator rejected it |
| `CANCELLED_BY_REQUEST` | Cancelled through the cancel endpoint |
| `CANCELLED_BY_OPERATOR` | An operator chose `CANCEL` after retries ran out |
| `COMPENSATION_FAILED` | Rollback failed. Needs manual cleanup |
| `REPLACEMENT_FAILED` | Reissue couldn't start the replacement |
| `CARD_NOT_FOUND` | Reissue of an unknown card |
| any other upper-case code | A business refusal from the processor, such as `ACTIVATION_DECLINED` |

**Typical timing:** a normal card is `ACTIVE` within about 1 second. A confirmation timeout parks after 10 seconds. A step that keeps failing parks after about 30 seconds of retries.

## 6. Screens the current API supports

| Screen | Uses |
|---|---|
| Apply wizard | `POST /v1/card-requests` |
| Request and case page | `GET /v1/card-requests/{id}` or `/v1/cases/{id}`, polled; approvals, OTP and cancel |
| Card page | `GET /v1/cards/{id}`; problems, replacement, reissue |
| My cards | `GET /v1/cards?customerRef=` |
| Operator queue | `GET /v1/card-requests?open=true` |
| Renewals | `/v1/renewals/*`, `GET /v1/card-requests?journey=RENEW` |
| Reconciliation | `/v1/reconciliations/*` |
| Demo controls (development only) | `GET /mock-admin/events/{tenant}/{requestId}/next`, `POST /mock-admin/events/{tenant}/{requestId}` `{"type"}`, `GET /mock-admin/production/{tenant}`, `GET` and `PUT /mock-admin/partners/{tenant}` `{"autoEvents","delayMs"}`, `POST /mock-admin/cards/{tenant}/{cardId}/atm-capture`, `/first-use` and `/expire-soon`, `GET /mock-admin/otp`, plus failures, counters and reset |

## 7. Backend gaps that affect the frontend

| Gap | Workaround now | Planned |
|---|---|---|
| No CORS | Dev server proxy | Configure when the UI's host is known |
| The list endpoint has no paging | It returns the newest 200 | Milestone 7 |
| No authentication or roles | Tenant header, and `role` and `reviewer` as sent by the client | Before production |
| Polling only | Poll every second | Not planned |
| No OpenAPI spec | This document | Milestone 7 |
| Nightly run results not readable through the API | Temporal Web UI | Not planned yet |
| Retry attempt counts not in progress | Temporal Web UI | Milestone 7 |
