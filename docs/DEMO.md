# Demo script: physical cards

Six journeys, all in the UI. You never need Postman, a console or the Temporal UI to finish one. Allow about 25 minutes for all six.

## Before you start

1. Backend: `infra\scripts\restart-all.cmd` in `Temporal`.
2. UI: `npm run dev` in `Temporal-UI`, then open http://localhost:5173.
3. Press **Simulator → Reset everything** for a clean start.

| In the top bar | What it does |
|---|---|
| **Customer / Operator** | Switches who you are. There is no login. |
| **Acting as** | The operator's name. The same name can't approve a request it raised. |
| **Pace** | 0, 1 or 3 seconds before each automatic step, for new requests. Use 1 when presenting. |
| **Bank** | Bank A or Bank B |

Good to know:

- **The waits are short but real.** Activation must start within 10 minutes of delivery, and an offer or question is open for 10 minutes. `api-app/src/main/resources/application.yml` lists every wait, and each has an environment variable.
- **"Ask me" stops often.** A clean debit card parks four times before production, a credit card five.
- **The one-time password is shown on the page.** The PIN is checked and thrown away in the browser.
- **Closed requests are deleted after 24 hours.** The cards are kept in the mock's memory, so they are lost when the mocks restart.
- **After changing workflow code,** finish or reset running requests first. Their recorded history belongs to the old code.

## 1. Debit card, start to finish

1. **Customer → Apply.** Keep *Debit, all clear*. Tick the fees, then the consent (point out that it starts empty). On the last step keep *Ask me at every decision* and submit.
2. The request waits for the bank, and the customer has no approval buttons. Switch to **Operator**.
3. Approve KYC, clear sanctions, clear fraud, approve the final decision. Steps 18 to 27 then run by themselves.
4. The order is with the bureau. Point out that **Cancel** has gone: this is the point of no return.
5. **Demo controls:** *Bureau accepts*, *Card is made and passes*, *Courier picks it up*, *Delivered*.
6. Switch to **Customer**. *Activate card*, type the code shown, set a PIN, then choose where the card works.
7. *Make a purchase* in Demo controls shows step 46. Two minutes without one is recorded as not observed. The request then completes, with all 47 steps listed.

## 2. Credit card with a lower offer

1. **Apply → Credit, lower offer**, *Ask me*, submit.
2. **Operator:** approve KYC, sanctions and fraud. At *Credit decision* the supported limit is filled in: press *Offer lower limit*.
3. **Customer:** accept the offer.
4. **Operator:** final decision. *Details* shows the requested and approved limits.

## 3. A rejection

1. **Apply → KYC needs review**, *Automatic*, submit. It parks even in automatic mode.
2. **Operator:** *Reject* is disabled until you choose a reason.
3. **Customer:** the reason is shown in plain words, and the undo steps appear at the bottom of the list.

To show separation of duties, choose channel *Branch* on the details step with staff ID `ops-1`. As operator `ops-1` the approval is refused. Change **Acting as** to `ops-2` and it is accepted.

## 4. Failed delivery

1. **Apply → Debit, all clear**, *Automatic*, submit.
2. *Bureau accepts*, *Quality check fails*: the faulty card is destroyed and a new one ordered. *Bureau accepts*, *Card is made and passes*.
3. *Courier picks it up*, *Delivery attempt fails*: one redispatch is allowed. *Courier picks it up*, *Delivery attempt fails* again.
4. The card is held for 30 seconds, then destroyed. The card is closed and the fee reversed.

## 5. Lost card to reissue

Use an active card (journey 1 with *Automatic* is quickest).

1. Open the card and press **Lost**. It is blocked before anything else is asked.
2. *All are mine*, then tick the consent and *Send a new card*.
3. *Follow the reissue*: production, delivery and activation again, this time with a new number and a new PIN.
4. Open the old card: closed. A permanently blocked card has no way back.

Also worth showing: **I can't find it** (locked, then unlocked with a code), **ATM keeps the card** (the bank opens the case, which appears in the operator's queue), and **Close this card**.

## 6. Renewal

1. On an active card press *Make a purchase*, then *Make it expire soon* (4 minutes).
2. **Operator → Renewals → Run renewal check.** One renewal starts. Run it again: the card is not renewed twice.
3. Open the renewal. In *Ask me* mode the operator approves eligibility first.
4. **Customer:** *Send me the new card*, or *Decline* to let the old one end at its expiry.
5. Go through production, delivery and activation. The number and PIN carry over, so there is no PIN step.
6. The old card closes when the new one is activated. If you take longer than 4 minutes, it expires first, and the step list says so.

## If something looks stuck

| What you see | What to do |
|---|---|
| "Waiting for the customer" or "Waiting for the bank" | Switch view |
| No partner event is possible | The request is waiting for a decision, not a partner |
| A step needs you | A partner is failing. Switch the rule off in the Simulator, then *Retry* |
| Duplicate request | The same customer, account and product already has an open request |
