# What changed in Milestone 4

Physical debit and credit cards, from application to renewal, driven from the UI. Virtual cards are switched off but kept. The reasons behind the design are amendments A13 to A25 in [design-amendments.md](design-amendments.md).

## For people using the application

| Before (Milestone 3) | Now |
|---|---|
| One console | Customer and Operator views, switched in the top bar |
| Virtual cards | Physical debit and credit cards |
| One form | Six-step wizard, with consent that starts empty |
| Operators decide on problems only | Decide at every check, or only on exceptions, chosen per request |
| Reissue | Recovery cases, replacement, reissue, renewal and closing a card |
| Requests remembered in one browser | An operator queue that also shows what the bank started |
| A list of 7 steps | All steps of the specification with rules, stages and who is awaited |
| Cards listed by ID | Each card drawn with its masked number, name, expiry and status, on Home, the card page and the request page |
| Simulator page | Demo controls on the request and card pages as well |

How to use it: [USER_GUIDE.md](USER_GUIDE.md). How it runs: [APPLICATION_FLOW.md](APPLICATION_FLOW.md).

## For developers

**Added**

| Area | What |
|---|---|
| Workflows | `PhysicalCardWorkflow`, `CardRecoveryWorkflow`, `CardReplacementWorkflow`, `PhysicalReissueWorkflow`, `CardRenewalWorkflow`, `RenewalSweepWorkflow`, and the shared stages |
| Activities | `PhysicalCardActivities`, 21 methods |
| Ports and adapters | Core banking, screening, credit, bureau, courier, OTP, card lifecycle |
| API | List, cards, problems, replacement, cases, OTP, renewals, partner webhook |
| Mocks | Partner endpoints, card state machine, partner events, demo endpoints |
| Temporal | Search attributes `Journey`, `PendingActor`, `CustomerRef`; schedules `renewal-check-{tenant}`, created paused; a data converter shared by the API and worker |
| Scripts | `register-search-attributes.cmd`, `scenarios-physical.ps1` |
| Tests | 156 unit tests (was 69), 46 live scenarios (was 32), 42 UI unit tests (was 31), 27 browser tests |

**Changed behaviour to know about**

| Change | Effect |
|---|---|
| `POST /v1/card-requests` with `VIRTUAL` | `400 UNSUPPORTED_CARD_TYPE`, unless `VIRTUAL_CARDS_ENABLED=true` |
| `POST /v1/cards/{id}/reissue` | Starts the physical reissue for a physical card, and needs `consentGiven`. Virtual cards use the old path, if enabled. |
| Approvals | May carry `role`, `reasonCode`, `limitMinor` and `controls`. Older bodies still work for virtual cards. |
| Progress | New fields, all optional: `requestStatus`, `journey`, `facts`, and more on each step and pending review |
| Reconciliation | A card locked, replaced, expired or closed after issuance is not a mismatch |
| Orphan test card | Is now `PHYSICAL_DEBIT_STANDARD` |
| Mock event IDs | Letters only. About 2% of UUIDs looked like card numbers to the API and were refused. |
| Card-number scanner | Ignores millisecond times and UUIDs, which match by chance |
| Card numbers | One fake range per product, never the same number twice. `GET /v1/cards` replies now have `last4` (A25). |
| UI routes | `/new` redirects to `/apply`. `/reissues/:id` is gone. Added `/apply`, `/cases/:id`, `/cards/:cardId`, `/ops`, `/ops/production` and `/ops/renewals`. |
| UI memory | Starts fresh (`card-console.tracked.v2`), so old virtual requests aren't listed |

**Unchanged:** `VirtualCardWorkflow`, `ReissueWorkflow`, their tests and recorded behaviour. No workflow, signal, update, query or step was renamed.

## Upgrading a machine that ran Milestone 3

1. Run `infra\scripts\restart-all.cmd`. It registers the new search attributes, which Temporal doesn't add to an existing database by itself.
2. If you start services one by one, run `register-search-attributes.cmd` after `start-temporal.cmd`.
3. In `Temporal-UI`, restart `npm run dev`.
4. Nothing needs to be migrated. Old virtual requests stay visible in the Temporal Web UI until retention deletes them.

## Known limits

- No login: the operator's name and the view are taken on trust.
- Current card status and test cards live in the mocks' memory (A17).
- Finished requests are deleted after 24 hours. A request key reused after that could start a second card (A4, Milestone 7).
- Each request is its own production batch.
- Simulated: the HSM, network and wallet updates, linked services and authorisation. Not built: onboarding, disputes, instant branch issuance, add-on and prepaid cards. The full list is in the [plan, section 5.11](PHYSICAL_CARD_PLAN.md).
- The Postman collection covers virtual cards only.
