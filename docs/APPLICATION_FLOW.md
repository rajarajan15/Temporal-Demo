# Application flow

How a click becomes a workflow, and how each journey runs. The steps themselves are in [PHYSICAL_CARD_SPEC.md](PHYSICAL_CARD_SPEC.md), and the code behind them in [architecture section 14](architecture.md#14-physical-cards-milestone-4).

1. [The parts](#1-the-parts)
2. [How each kind of click travels](#2-how-each-kind-of-click-travels)
3. [Issuing a card](#3-issuing-a-card)
4. [Production, delivery and activation](#4-production-delivery-and-activation)
5. [Recovery](#5-recovery)
6. [Replacement, reissue and renewal](#6-replacement-reissue-and-renewal)
7. [Statuses](#7-statuses)
8. [Failure, undo and restart](#8-failure-undo-and-restart)

## 1. The parts

```mermaid
flowchart LR
    U[Browser UI<br/>port 5173] -->|/v1| A[API<br/>port 8080]
    U -->|/mock-admin, demo buttons| M[Mock partners<br/>port 8091]
    A -->|start, update, query, signal, list| T[(Temporal<br/>port 7233, UI 8233)]
    W[Worker] -->|polls for tasks| T
    W -->|activities over HTTP| M
    M -->|webhooks| A
    A -->|card state, OTP check| M
```

| Part | Its job |
|---|---|
| UI | Shows progress, takes decisions. Holds no business rules. |
| API | Checks input, then talks to Temporal. Runs no business steps. |
| Temporal | Records every step and wait. Restarts nothing twice. |
| Worker | Runs the workflow code (what happens next) and the activities (calls to partners) |
| Mock partners | KYC, screening, credit, core banking, bureau, courier, OTP, card processor |

## 2. How each kind of click travels

| Click | Path | Temporal operation |
|---|---|---|
| Submit, report a problem, replace, reissue, run renewal check | UI to API | Start workflow |
| Approve, reject, accept, set PIN, cancel | UI to API | Update. The workflow's validator can refuse it before it is recorded. |
| One-time password | UI to API to OTP mock, then API to Temporal | Update with the result only. The code never reaches Temporal. |
| Bureau or courier button | UI to mock to API webhook | Signal |
| ATM keeps the card | UI to mock to API webhook | Start a recovery workflow |
| The page's own refresh | UI to API | Query, once a second |
| Operator queue | UI to API | List workflows by search attributes |
| Card page | UI to API to processor mock | None |

A decision:

```mermaid
sequenceDiagram
    participant O as Operator
    participant A as API
    participant T as Temporal
    participant W as Workflow
    Note over W: parked: pendingReview says who may do what
    O->>A: POST approvals (action, role, reason)
    A->>T: update review
    T->>W: validator
    alt wrong action or role, no reason, or own request
        W-->>O: 409 with a code, nothing recorded
    else allowed
        W-->>O: 200
        Note over W: continues with the next step
    end
```

A partner event:

```mermaid
sequenceDiagram
    participant U as Demo button
    participant M as Mock bureau
    participant A as API
    participant W as Workflow
    W->>M: activity: submit order submitToBureau-1
    U->>M: bureau accepts
    M->>A: webhook (event ID, request ID, order)
    A->>W: signal partnerEvent
    Note over W: kept if early, ignored if repeated,<br/>matched to the order it answers
```

A one-time password:

```mermaid
sequenceDiagram
    participant C as Customer
    participant A as API
    participant S as OTP mock
    participant W as Workflow
    W->>S: activity: send code
    C->>A: POST otp (code)
    A->>S: verify code
    S-->>A: verified, attempts left
    A->>W: update OTP_VERIFIED or OTP_WRONG
```

## 3. Issuing a card

```mermaid
flowchart TD
    S[1-8 Wizard: request, terms, details, consent, documents] --> C9[9 Complete?]
    C9 -->|missing| I[Customer sends it] --> C10
    C9 --> C10[10 Duplicate?]
    C10 -->|yes| R[Rejected]
    C10 --> C11[11 Account, debit only]
    C11 -->|not eligible| R
    C11 --> K[12 KYC] --> SA[13 Sanctions] --> F[14 Fraud, can be held]
    F --> CR[15 Credit, credit only]
    CR -->|lower limit| OF[Customer accepts or declines]
    OF -->|accepts| D
    OF -->|declines or no answer| E[Ended]
    CR --> D[16 Final decision]
    D -->|more information| I2[Customer sends it] --> D
    K -->|reject| R
    SA -->|reject| R
    F -->|reject| R
    CR -->|reject| R
    D -->|reject| R
    D -->|approve| N[17 Customer told]
    N --> CC[18-25 Account link, fee, number, security values, controls]
    CC --> P[26-33 Production] --> DL[34-38 Delivery] --> AC[39-45 Activation]
    AC --> FU[46 First purchase] --> CL[47 Closed]
```

Who answers the decisions depends on the request's mode:

| Check | Ask mode | Automatic mode |
|---|---|---|
| KYC | Operator | Passes if approved, rejected if KYC rejects, operator if unsure |
| Sanctions | Operator | Operator only for a possible match |
| Fraud | Operator | Operator only for a signal |
| Credit | Operator | Approved, offered a lower limit, or declined by the assessment |
| Final decision | Operator | Operator only if staff raised it, or anything above needed a person |

## 4. Production, delivery and activation

These stages are written once and used by issuance, replacement, reissue and renewal.

```mermaid
flowchart TD
    B[26 Batch, 27 Print data<br/>heartbeats] --> PN{{Point of no return:<br/>cancel refused from here}}
    PN --> SU[28 Send to bureau] --> RC[29 Bureau answers]
    RC -->|rejected| OP[Operator: resend or cancel]
    OP -->|resend| SU
    RC -->|accepted| MK[30 Make, 31 Quality check]
    MK -->|faulty, up to 2 remakes| SU
    MK -->|faulty again| OP2[Operator: retry or cancel]
    OP2 -->|retry| SU
    MK -->|passed| PK[32 Pack, 33 Reconcile] --> DI[34 Dispatch]
    DI --> TR[36 Track]
    TR -->|failed, one more try| RD[38 Redispatch] --> TR
    TR -->|failed again or returned| HO[Held, destroyed, undone]
    TR -->|delivered| W[Activation window<br/>with reminders]
    W -->|not started: debit| BL[Blocked]
    W -->|not started: credit| CO[Asked for consent]
    CO -->|no| CL[Closed with its account]
    CO -->|yes| OT
    W -->|39 started| OT[40 One-time password]
    OT -->|3 wrong| LK[Operator resets] --> OT
    OT --> PI[41 PIN, unless it carries over] --> AV[42 Active, 43 Systems told, 44 Controls]
```

## 5. Recovery

```mermaid
flowchart TD
    R[C1 Reported, or ATM keeps the card] --> P{C4 Protect first}
    P -->|misplaced, ATM| LO[Temporarily locked]
    P -->|lost, stolen, fraud, not received| BL[Blocked for good]
    P -->|close| CZ[Closed]
    P -->|PIN, damaged| NO[No block]
    LO -->|misplaced| T[C7 Recent transactions]
    BL --> T
    T -->|misplaced| FD{C8 Found?}
    FD -->|yes, after OTP| AC[Unlocked]
    FD -->|no| BL2[Blocked for good]
    NO -->|PIN| PN[C9 New PIN]
    LO -->|ATM| AT[C10 Operator: return or destroy]
    BL2 --> NX[C11 What next, with consent]
    T -->|blocked cards| NX
    NO -->|damaged| NX
    AT -->|destroyed| NX
    NX -->|reissue| RI[New number, new PIN]
    NX -->|replacement| RP[Same number]
    NX -->|nothing| EN[C12 Closed]
```

If the card's own request is still running (for example, the card is on its way), the case signals it to stop. Before activation it undoes itself. After activation nothing is undone.

The new card starts as a child workflow that keeps running when the case closes.

## 6. Replacement, reissue and renewal

| | Replacement | Reissue | Renewal |
|---|---|---|---|
| Started by | Customer, or a damaged-card case | A case, or an operator | The renewal check |
| First checks | One-time password, card still held, eligibility | One-time password (unless from a case), old card blocked if at risk, consent, eligibility and fraud | Eligibility and fraud; an unused card needs an operator |
| Customer choice | | | Can decline before the new card is made |
| Number | Same | New if lost, stolen, misused or not received | Same |
| PIN | Carries over | New with a new number | Carries over |
| Fee | 199.00, waived if the bank is at fault | 199.00 for lost or changed details, otherwise waived | Waived |
| Old card | Works until the new one is active, then replaced | Blocked at once if at risk, closed at the end | Works until the new one is active (closed) or it expires, whichever is first |
| Then | Production, delivery, activation | The same | The same |

```mermaid
flowchart LR
    BT[Run renewal check] --> SW[Renewal check workflow]
    SC[Schedule, created paused] -.-> SW
    SW -->|page of 25 cards, then continues as new| SW
    SW -->|one child per card, never twice| RN[Renewal]
    RN --> OF{Customer}
    OF -->|declines| EX[Old card expires]
    OF -->|continues, or no answer| NW[New card]
    NW --> RACE{First of}
    RACE -->|activated| C1[Old card closed]
    RACE -->|expiry timer| C2[Old card expired]
```

## 7. Statuses

The request:

```mermaid
stateDiagram-v2
    [*] --> RECEIVED
    RECEIVED --> IN_CHECKS
    IN_CHECKS --> IN_REVIEW: operator needed
    IN_REVIEW --> IN_CHECKS: decided
    IN_CHECKS --> PENDING_CUSTOMER: customer needed
    PENDING_CUSTOMER --> IN_CHECKS: answered
    PENDING_CUSTOMER --> EXPIRED: no answer in time
    IN_CHECKS --> APPROVED
    APPROVED --> COMPLETED
    IN_CHECKS --> REJECTED
    APPROVED --> CANCELLED
    IN_CHECKS --> CANCELLED
    APPROVED --> EXPIRED: not activated in time
```

After approval it also shows `IN_REVIEW` or `PENDING_CUSTOMER` while someone must act, then returns to `APPROVED`.

The card, as the processor enforces it:

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> PERSONALIZED
    PERSONALIZED --> IN_PRODUCTION
    IN_PRODUCTION --> PRODUCED
    IN_PRODUCTION --> PRODUCTION_FAILED
    PRODUCTION_FAILED --> IN_PRODUCTION
    PRODUCED --> SHIPPED
    SHIPPED --> DELIVERED
    SHIPPED --> RETURNED
    DELIVERED --> ACTIVE
    ACTIVE --> TEMP_LOCKED
    TEMP_LOCKED --> ACTIVE
    ACTIVE --> REPLACED
    ACTIVE --> EXPIRED
    ACTIVE --> BLOCKED
    TEMP_LOCKED --> BLOCKED
    TEMP_LOCKED --> EXPIRED
    SHIPPED --> BLOCKED
    DELIVERED --> BLOCKED
```

Any status can end as `CLOSED`. `BLOCKED` never returns to use. For now the mock processor owns the card's status, until a card service exists.

## 8. Failure, undo and restart

| What goes wrong | What happens |
|---|---|
| A partner is slow or down | Temporal retries with the same key, so nothing happens twice. After about 30 seconds an operator can retry or cancel. |
| A partner refuses | Not retried. The request ends and earlier steps are undone. |
| The answer is lost after the partner did the work | The retry gets the first result |
| Cancelled before the bureau | Undone in reverse: card record, fee, card account, application |
| The worker stops | Nothing is lost. It continues when a worker is back. Print data resumes from the last part done. |
| The API stops | Webhooks are retried, with the same event ID |
| An undo step fails | The request shows "Needs manual clean-up" |
| A decision is sent twice | With the same key, the first result is returned |
| The bureau or courier stays silent | After the wait, an operator chooses to keep waiting or cancel |
