# Task: turn the virtual card demo into a physical card demo

You are updating an existing, working application. Two sibling folders:

- `Temporal/` - backend: Java 25, Spring Boot 4.2.0, Temporal Java SDK 1.41.1, multi-module Maven, Windows scripts in `infra/scripts`
- `Temporal-UI/` - frontend: React 18, TypeScript, Vite, react-router, Vitest, puppeteer-core e2e

The business rules and numbered steps are in `PHYSICAL_CARD_SPEC.md` (next to this file).

## Goal

A demo where everything can be done and watched in the UI: a physical debit or credit card is issued, recovered, replaced, reissued and renewed. The backend really runs each journey in Temporal with mocked partners. Virtual card issuance is switched off for now.

## Read first, then plan

1. Read `Temporal/docs/architecture.md`, `Temporal/docs/design-amendments.md`, `Temporal/docs/frontend-context.md`, `Temporal-UI/README.md` and the spec.
2. Read the code you will touch: `StepRunner`, `VirtualCardWorkflowImpl`, `ReissueWorkflowImpl`, `CardActivitiesImpl`, the API controllers, mock services, `TemporalPlatformRecords`, and the UI pages, components, `lib/` and `api/`.
3. Check `git status`, work on a new branch, and run the existing builds and tests to get a baseline.
4. Give me a plan and wait for my approval. The plan must include a traceability table: every spec step ID (1-47, C1-C12, P1-P14, I1-I15, N1-N14) mapped to the workflow, step name, who or what completes it, and the UI screen. Use "not demonstrable" with a reason rather than silently dropping a step.

Where sources disagree: this prompt wins, then `design-amendments.md` for technical rules, then the spec. Tell me about any conflict you find.

## Decisions already made

- Card types: physical **debit** and **credit** only.
- Virtual: remove it from the UI, and have the API refuse `VIRTUAL` with `UNSUPPORTED_CARD_TYPE`. Keep `VirtualCardWorkflow`, its tests and the shared step engine, because virtual and agentic cards come back later.
- One web app with a **Customer** view and an **Operator** view, switched in the top bar. No login. Keep the bank (tenant) in the URL.
- Every approval and rejection is asked **inside the app**. No Postman, console or Temporal UI needed to complete a journey.
- Waits of days are shortened to seconds and are configurable.

## Keep the pre-filled defaults

The new-card form is pre-filled today (`DEFAULTS()` in `pages/NewCardPage.tsx`, `ReissuePanel.tsx`): customer `customer-<suffix>`, account `account-1`, amount `500.00`. Keep this behaviour and the scenario picker. Give every new field a default too: card type Debit, product `PHYSICAL_DEBIT_STANDARD` (credit equivalent for Credit), channel `APP`, name-on-card reference, delivery address reference `address-1`, delivery method courier, and income band for credit.

One exception: the fee/terms consent checkbox starts **unticked** (spec step 6: consent is never assumed).

## Backend

### Rules that must not break
- Do not rename existing workflows, signals, updates, queries or step names. Add new ones.
- Workflow code stays deterministic; configuration arrives as workflow input. `ArchitectureTest` must pass. The API never imports workflows, activities, ports or adapters.
- No card number, CVV, PIN, real name or real address in workflow input, history, search attributes, logs or API replies. Use references. Keep the card-number guard and history scanner.
- Every external write has an idempotency key `tenant:request:step`. Register compensation **before** the call (A3).
- Set the point of no return **before** `submitToBureau` (A2). Cancel is refused from then on. Cancel stays an update with a validator (A7).
- Callbacks carry the business request ID (A5). `DELIVERED` exists between shipped and active (A6).
- Concrete steps live in `workflows`; `engine-core` stays generic (A9).

### New journeys
- `PhysicalCardWorkflow`: spec steps 1-47. Steps 1-8 happen in the UI wizard; record them as completed from the submitted data, with consent version and time. Every spec step must appear as its own entry in `progress`, with its ID and stage.
- Recovery (C1-C12): reasons misplaced, lost, stolen, fraud, forgot PIN, PIN attempts exceeded, captured by ATM, damaged, not received. Temporary lock, unlock, permanent block, PIN reset.
- Replacement (P1-P14), reissue (I1-I15), renewal (N1-N14). Replacement and renewal normally keep the card number; reissue for an at-risk card gets a new one. Renewal starts from an operator button "Run renewal check"; the customer can decline before dispatch.
- Recovery hands over to replacement or reissue. Reuse the production, delivery and activation logic across journeys instead of copying it. Decide whether the existing `ReissueWorkflow` is extended or superseded and explain why.
- Demonstrate the failure column too: remake after a failed quality check, bureau rejects, failed delivery with limited retries then destroy, wrong OTP lockout, activation window expiry (debit: block; credit: ask for OTP consent, otherwise close and block).

### Decisions an operator or customer makes
Default demo mode is **"Ask me at every decision"**: the workflow parks and waits. A second mode, "Automatic", lets clean cases pass and parks only on exceptions. The mode is chosen per request.

| Decision | Spec | Actions |
|---|---|---|
| KYC | 12 | Approve, Reject |
| Sanctions screening | 13 | Clear, Reject |
| Fraud check | 14 | Clear, Hold, Reject |
| Credit assessment (credit only) | 15 | Approve limit, Offer lower limit (customer accepts or declines), Reject |
| Final decision | 16-17 | Approve, Reject, Ask for more information |
| Reissue, replacement, renewal eligibility | I5, P4, N2 | Approve, Reject |
| Retries exhausted | any | Retry, Cancel |

Add review kinds for these with the allowed actions enforced by the update validator. Rejections require a reason code, shown to the customer. For staff-assisted requests, the person who raised it cannot approve it.

### Partner events
Add mocks for core banking checks, screening, credit, card bureau, courier and OTP, behind new ports and HTTP adapters, with the existing failure injection. Bureau, courier and ATM-capture events are triggered by demo buttons: UI -> mock admin -> mock sends a webhook -> API signals the workflow. De-duplicate by event ID and keep events that arrive early. Events: bureau accepted/rejected, produced, quality check failed, dispatched, delivered, delivery failed, returned.

### PIN, OTP and card data
- Green PIN: the PIN screen validates 4 digits in the browser, then **discards** the value and sends only "PIN set". Label it as a simulation.
- OTP: fixed demo code shown on screen, limited attempts.
- The mock keeps any fake card number internally and never returns it.

### Card state and statuses
Add `TEMP_LOCKED`, `REPLACED`, `EXPIRED`, `CLOSED`; reuse `BLOCKED` for permanent block (hotlisted). A finished issuance workflow cannot show later changes, and there is no card service yet. For this demo, make the mock processor the owner of current card state and have it refuse invalid transitions (for example unlocking a blocked card, or replacing an already replaced card). The UI needs a read path for current state. Mark this as temporary in the docs.

### Things that will silently break
- `TemporalPlatformRecords` lists only `VirtualCardWorkflow`: include the new workflows, and update reconciliation's mismatch rules for the new statuses.
- Register new workflows and activities in `worker-app/application.yml`, and any new search attribute in `start-temporal.cmd` and the scenario runner.
- `CardActivitiesImpl.validateRequest`, `CardRequestController` and `ReissueController` hard-code `VIRTUAL`.
- Temporal retention is 24 hours, so closed requests disappear. Say so in the UI.

## Frontend

- Keep the existing look, routing, polling, idempotency-key handling, `newKey()` guard, guide/tour and technical-details switch. Extend them; do not rebuild.
- **Customer view:** apply wizard (card type, disclosure, details, consent, documents, submit), my requests, status timeline, delivery tracking, activate (OTP, PIN), controls, report a problem, accept or decline offers and renewal.
- **Operator view:** one decision queue (built from locally tracked requests, since there is no list endpoint; or add a small one and tell me), request detail with Approve/Reject panels, production and delivery board, renewal check, reconciliation.
- **Flow display:** a stage bar (request, checks, creation, production, delivery, activation) above a step list showing step ID, plain-language name, business rule, status, who is being waited on, and time. Highlight the current step and show undo steps.
- **Demo panel on the request page:** the next possible partner event as a button, plus failure buttons, so a presenter never has to leave the page.
- **Demo pace:** a setting that delays automatic steps by 0, 1 or 3 seconds, implemented with a durable workflow timer from workflow input.
- Update every virtual-card text and value: `api/types.ts`, `lib/labels.ts`, `lib/scenarios.ts`, `CardFields`, `RequestItem`, home, new card, request detail, demo page mock list, checklist, tours, README.

## Work in milestones

Stop after each one, tell me how to try it, and wait.

1. Physical issuance end to end with approvals (virtual switched off).
2. Activation, green PIN, non-activation handling.
3. Recovery.
4. Replacement, reissue, renewal.
5. Failure demos, reconciliation, guide, docs.

## Done means

- `infra\scripts\build.cmd`, `npm run typecheck`, `npm test` and `npm run build` pass.
- New workflow tests (time-skipping server) for each journey, each rejection and each compensation; replay and card-number scan cover the new workflows.
- `run-scenarios` and `e2e/run.mjs` updated and passing.
- Docs updated: both READMEs, `architecture.md`, `frontend-context.md`, new amendments for what you changed.
- A `DEMO.md` script: happy debit path, credit with a lower-limit offer, a rejection, failed delivery, lost card to reissue, and renewal.

Report what you ran and what you could not run. Never describe something as working unless you ran it.
