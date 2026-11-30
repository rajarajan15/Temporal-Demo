# User guide

How to use the card issuance application in the browser, as a customer and as a bank operator. To present it, follow the [demo script](DEMO.md). To understand what happens behind each click, read [APPLICATION_FLOW.md](APPLICATION_FLOW.md).

1. [Start the application](#1-start-the-application)
2. [Find your way around](#2-find-your-way-around)
3. [As a customer](#3-as-a-customer)
4. [As an operator](#4-as-an-operator)
5. [Demo controls: the outside world](#5-demo-controls-the-outside-world)
6. [Steer the outcome](#6-steer-the-outcome)
7. [What the statuses mean](#7-what-the-statuses-mean)
8. [Settings](#8-settings)
9. [When something looks wrong](#9-when-something-looks-wrong)

## 1. Start the application

You need the toolchain from the [README](../README.md#setup) and Node.js 18 or later.

| Step | Where | Command |
|---|---|---|
| 1. Start the backend | `Temporal` | `infra\scripts\restart-all.cmd` (builds first), or `infra\scripts\start-all.cmd` if it is already built |
| 2. Install the UI once | `Temporal-UI` | `npm install` |
| 3. Start the UI | `Temporal-UI` | `npm run dev` |
| 4. Open it | Browser | http://localhost:5173 |

Four backend windows open: Temporal, mocks, worker and API. Leave them open. To stop them, run `infra\scripts\stop-all.cmd`. Stop the UI with Ctrl+C.

The first visit starts a short tour. Press **? Guide** (or the <kbd>?</kbd> key) to replay it, read how-tos, or look up a status.

## 2. Find your way around

Everything is in the top bar:

| Control | What it does |
|---|---|
| **Customer / Operator** | Changes who you are. There is no login. The operator view has an orange line under the bar. |
| **Acting as** (operator) | Your operator name. The same name can't approve a request it raised. |
| **Pace** | Pauses 0, 1 or 3 seconds before each automatic step of requests you start from now on. |
| **Bank** | Bank A or Bank B. Each bank sees only its own requests and cards. |
| **Guide** | Help, how-tos and the meaning of each status. |

| View | Pages |
|---|---|
| Customer | Home, Apply, My requests |
| Operator | Home, Queue, Production, Renewals, Reconciliation, Simulator |

Request, case and card pages open in both views. If it is the other side's turn, the page says so and offers a button to switch.

### The request page

This page follows any journey from start to finish:

- **Stage bar:** request, checks, creation, production, delivery, activation.
- **Banner:** what is happening, and what someone needs to do. Every decision, code, PIN and choice is made here.
- **Progress:** every step with its number, business rule, status, who it waits for, and time. The current step is highlighted. Undo steps appear at the bottom.
- **Demo controls:** what the card bureau or courier does next.
- **Actions:** cancel, while that is still possible.
- **Details:** fee, limits, tracking and links to the card.
- **Technical details** (a switch at the top): step codes, notes, and a link to the workflow in Temporal.

It updates every second by itself.

## 3. As a customer

### Apply for a card

Press **Apply**. Every field already has a test value, except two ticks you must give yourself.

| Step | What you do |
|---|---|
| 1. Card | Choose what the checks will find ([section 6](#6-steer-the-outcome)), debit or credit, and a product |
| 2. Fees and terms | Read them and tick. Credit shows a Key Fact Statement. |
| 3. Details | Customer, account, name and address references, delivery method, channel. For credit, also income band and limit. |
| 4. Consent | Tick to agree. It always starts empty. |
| 5. Documents | Credit needs an income declaration reference |
| 6. Review | Choose how decisions are made, then submit |

How decisions are made is chosen per request:

| Choice | Effect |
|---|---|
| **Ask me at every decision** | Stops at each check: four times for a debit card, at least five for credit |
| **Automatic** | Clean checks pass. Only exceptions stop. |

Use references such as `customer-1`, never a real name, address or card number. Anything that looks like a card number is refused.

Pressing Submit twice is safe: the same request ID is used, so there is never a second card.

### Follow it, and answer when asked

Home and **My requests** show what is waiting for you.

| The page says | What to do |
|---|---|
| More information needed | Send it. The request expires if you don't within the time shown. |
| A lower limit is offered | Accept or decline |
| Your card has arrived | Activate it |
| Enter the one-time password | Type the demo code shown on the page. Three wrong codes lock it until an operator resets it. |
| Set your PIN | Type four digits twice. The PIN is checked in your browser and thrown away. |
| Card controls | Choose where the card works, or keep the safe defaults |
| Keep your credit card? | It wasn't activated in time. Consent to keep it, or it is closed at no cost. |
| Your card is being renewed | Take the new card, or decline |
| Recent transactions, Did you find the card?, What next? | Part of a problem case, below |

**Cancel** a request on its page until the order goes to the card bureau. Steps already done are undone. After that, close or block the card instead.

### Use and manage a card

Open a card from Home, or from a finished request. The card is drawn as it would look: bank, product, the last 4 digits, name, expiry and its status. **Show back** turns it over. Beside it are its PIN state, where it works, and the new card if it was replaced. It also appears on a request's page once its number exists. On Home, cards that have ended are under **Past cards**.

The full number and CVV are never shown, because they never leave the card processor. The name is made up from the customer reference, because the platform holds no real names.

**Report a problem:**

| Problem | What happens |
|---|---|
| I can't find it | Locked for now. Found: unlock it with a one-time password. Not found: blocked for good and a new card is offered. |
| Lost, Stolen, Used by someone else | Blocked for good at once, before anything is asked. Then a new card with a new number and PIN is offered. |
| Forgot PIN | Set a new PIN |
| PIN locked | One-time password, then a new PIN |
| Damaged | A replacement with the same number and PIN is offered |
| Not received | For a card on its way: blocked, its delivery stops, and a new card is offered |
| Close this card | The card ends. A request still running stops. |

A new card is sent only if you tick that you agree.

**Replace a damaged card** directly: tick the consent, say whether you still have the card, and press *Replace a damaged card*. If you no longer have it, it is treated as lost and a case opens. The old card keeps working until the new one is activated.

A permanently blocked card is never unblocked, even if it is found.

## 4. As an operator

### Decide

**Queue** lists everything waiting for an operator, oldest first, including what the bank started (renewals and ATM cases). Open one and use the banner:

| Decision | Choices |
|---|---|
| KYC review, Eligibility | Approve, Reject |
| Sanctions screening | Clear, Reject |
| Fraud check | Clear, Hold, Reject |
| Credit decision | Approve limit, Offer lower limit, Reject |
| Final decision | Approve, Reject, Ask for more information |
| A step needs you | Retry, Cancel and undo |
| Bureau rejected the order, Production keeps failing | Retry, Cancel and undo |
| Locked after wrong codes | Retry (after verifying the customer), Cancel and undo |
| Card captured by an ATM | Return to customer, Destroy |

- The check's result is shown as a hint.
- **A rejection needs a reason.** The customer sees it in plain words.
- **You can't approve what you raised.** For a branch, phone or staff request, the staff ID on the form is the raiser. Change **Acting as** to another name.

### Production and delivery

**Production** lists every card order with its batch, bureau and courier state, and the next event as a button. The totals show that every ordered card is accounted for: produced, faulty or still being made. Tick *Clean orders run by themselves* to skip the buttons.

### Renewals

**Run renewal check** finds usable cards expiring within 30 days that aren't already being replaced, and starts one renewal each. A card is never renewed twice for the same expiry. A card that was never used needs an operator's approval even in automatic mode. To try it, open an active card and press *Make it expire soon*.

### Reissue

On a card page in the operator view, choose a reason and press **Reissue this card**. You are recorded as the person who raised it.

### Reconciliation

Compares the processor's cards with the platform's and lists mismatches. A card that was later locked, blocked, replaced, expired or closed is not a mismatch. Create an orphan card in the Simulator to see one.

### Simulator

Makes a partner slow, unavailable or refuse, for the next requests of this bank. A banner shows while anything is on. **Reset everything** switches it all off and clears the test cards for both banks.

## 5. Demo controls: the outside world

The card bureau, courier and shops are not real, so you press what they do. Buttons appear only when that event is possible.

| Button | Where it appears |
|---|---|
| Bureau accepts, Bureau rejects the order | After the order is sent |
| Card is made and passes, Quality check fails | After the bureau accepts |
| Courier picks it up | After packing |
| Delivered, Delivery attempt fails, Returned to sender | While on the way |
| Make a purchase | Active card |
| ATM keeps the card | Active card. The bank opens a case, which appears in the operator's queue. |
| Make it expire soon | Active card. It then expires in 4 minutes. |

| Failure | What the application does |
|---|---|
| Bureau rejects | Stops for an operator to resend or cancel |
| Quality check fails | Remakes the card, twice at most. The next failure stops for an operator. |
| Delivery fails | Sends it once more. After a second failure, or a return, the card is held 30 seconds, destroyed, closed, and the fee reversed. |
| Not activated in time | Reminders, then debit is blocked and credit asks for consent |

## 6. Steer the outcome

Choose a scenario on the first step of Apply, or type these words into the reference fields yourself:

| Scenario | How it works | Result |
|---|---|---|
| Debit, all clear | Customer `customer-...` | Every check passes |
| KYC needs review | Customer starts with `review` | Stops for an operator |
| KYC rejects | Customer starts with `reject` | Rejected in automatic mode; an operator decides in ask mode |
| Sanctions match | Customer contains `match` | Stops for an operator |
| Fraud signal | Customer contains `recentchange` | Clear, hold or reject |
| Frozen account | Account contains `frozen` | Rejected |
| Credit, approved | Income band High | The requested limit |
| Credit, lower offer | Income band Low | Half the requested limit is offered |
| Credit, declined | Income band None | Declined |
| Missing document | Credit without a document | The customer is asked for it |

Income band Medium approves up to 2,000.00 and offers that when more is asked for.

Only one request per customer, account and product can be open at a time. A second one is rejected as a duplicate.

## 7. What the statuses mean

A request and its card each have their own status.

| Request status | Meaning |
|---|---|
| Received, In checks | Being processed |
| Waiting for the customer | The customer must act |
| In review | An operator must act |
| Approved | The card is being issued |
| Completed | Done |
| Rejected, Cancelled, Expired | Ended without a usable card, or the card wasn't activated in time |

| Card status | Meaning |
|---|---|
| Inactive | The record exists, the card can't be used |
| Personalised, In production, Produced | At the bureau |
| Production failed | Faulty, being remade |
| Dispatched, Returned, Delivered | With the courier, came back, or with the customer |
| Active | Usable |
| Temporarily locked | Paused, can be unlocked |
| Hotlisted (permanently blocked) | Never usable again |
| Replaced, Expired, Closed | Ended |

## 8. Settings

Waits that take days in real life are seconds here. Set an environment variable in the window that starts the API, before starting it.

| What | Variable | Default |
|---|---|---|
| Time to answer an offer or question | `CUSTOMER_RESPONSE_SECONDS` | 600 |
| Wait for the bureau or courier before an operator is asked | `PARTNER_WAIT_SECONDS` | 1800 |
| Time to start activation | `ACTIVATION_WINDOW_SECONDS` | 600 |
| Between reminders | `REMINDER_SECONDS` | 120 |
| Time to consent to keep a credit card | `OTP_CONSENT_WINDOW_SECONDS` | 180 |
| Time to choose controls | `CONTROLS_WINDOW_SECONDS` | 300 |
| Wait for a first purchase | `FIRST_USE_WAIT_SECONDS` | 120 |
| Returned card is held for | `HOLDING_PERIOD_SECONDS` | 30 |
| Demo one-time password (set for the mocks) | `DEMO_OTP_CODE` | 246810 |
| Accept virtual cards through the API | `VIRTUAL_CARDS_ENABLED` | false |

For example, to show a card being blocked for not being activated:

```bat
set ACTIVATION_WINDOW_SECONDS=30
set REMINDER_SECONDS=10
infra\scripts\start-all.cmd
```

Fees, delivery attempts, remakes, code attempts, the renewal lead time and whether the PIN carries over are in `api-app\src\main\resources\application.yml`. Rebuild after changing that file. A change applies to requests started afterwards.

**What is kept, and for how long:** finished requests are deleted after 24 hours. Running ones stay. Cards live in the mocks' memory and are lost when the mocks restart. Your view, name, pace and list of requests are remembered in your browser.

## 9. When something looks wrong

| You see | Do this |
|---|---|
| "The backend is not reachable" | Start the backend. Check that the API window has no error. |
| The page can't load any data, though the backend runs | Start the UI from the `Temporal-UI` folder, so it forwards calls to the backend |
| "Waiting for the bank" or "Waiting for the customer" | It is the other side's turn. Switch view. |
| No partner event is possible | The request is waiting for a decision, or preparing print data (a few seconds) |
| "A step needs you" | A partner failed too long. Switch the rule off in the Simulator, then Retry. |
| "Waiting for the card bureau" for a long time | Press the next event in Demo controls |
| You can't approve | Read the message: choose a reason, change **Acting as**, or switch view |
| Duplicate request | The same customer, account and product has an open request. Finish or cancel it. |
| Every new request fails with "engine unavailable" although Temporal runs | Run `infra\scripts\register-search-attributes.cmd` |
| "This request no longer exists" | It finished more than 24 hours ago, or belongs to the other bank |
| My cards disappeared | The mocks were restarted or reset |
| After changing workflow code, an old request is stuck | It was started by the old code. Cancel it, or start with an empty database ([README](../README.md#where-the-data-goes)). |
