# Physical card business specification

Business reference for CLAUDE_CODE_PROMPT.md. Scope here is physical debit and credit cards only: ignore rows about other card types. Regulatory notes are selected India and US points, not a full compliance review.

A design for issuing physical cards for a bank that already has its BIN, from the first request through recovery, replacement, reissue and renewal.

### Scope and who is involved

It covers new issuance, recovery, replacement, reissue and renewal of physical cards. Virtual and agentic cards will be added later: the flow stays, and only their steps change. The bank already has its BIN, network connection and keys.

| Who | Responsibility |
|---|---|
| Customer | Requests the card, gives consent, receives and activates it |
| Branch or support staff | Assisted requests and customer help |
| Operations team | Checks exceptions, tracks production and delivery |
| Risk, compliance and credit teams | KYC, screening, fraud and credit decisions |
| Issuance platform | Runs the journey, applies the rules, records every step |
| Card bureau | Makes the physical card |
| Courier | Delivers it |
| Card network | Carries the card's transactions |

| Card type | Extra business rule |
|---|---|
| Debit | Needs an eligible savings or current account |
| Credit | Needs a credit decision, limit and billing cycle |
| Prepaid | Needs money loaded; verification depends on the product |
| Add-on | Needs the main holder's request |
| Corporate | Needs company approval and limits per employee |
| Co-branded | Needs partner-specific product setup and design |

### The flow

A stage starts only when the one before it succeeds. The card cannot be used until stage 6 is complete.

### Business logic: request to decision (steps 1 to 17)

Limits, time periods and fees are the bank's policy choices unless a regulation is linked.

#### 1. Request and consent

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| 1 | Customer asks for a card (branch, app, net banking, phone, staff) | A card is issued only on the customer's request | Request opened | No card |
| 2 | Identify the customer | Existing customer is verified; new customer is onboarded first | Identity confirmed | Stop |
| 3 | Show eligible cards | Depends on account, customer segment, age and cards already held | Card chosen | Offer alternatives |
| 4 | Disclose fees and terms | Customer sees them before agreeing | Disclosure recorded | Cannot proceed |
| 5 | Capture details: name on card, address, add-ons | Name fits card rules; a changed address is verified | Details saved | Ask for correction |
| 6 | Take consent | Explicit, never assumed; keep version and time | Consent stored | Cannot submit |
| 7 | Collect documents and declarations | Only what the product and customer type need | Documents attached | Request again |
| 8 | Submit and acknowledge | One reference number per request | Received | Retry without duplicating |

#### 2. Checks and decision

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| 9 | Completeness check | All mandatory items present | Ready to check | Pending customer |
| 10 | Duplicate and existing card check | No second open request; respect cards-per-account policy | Unique request | Show existing request |
| 11 | Account check | Debit: eligible account that is active and not frozen or dormant | Account eligible | Fix account or reject |
| 12 | KYC check | Verification is complete and current | Passed | Update KYC first |
| 13 | Sanctions and money laundering screening | A possible match is reviewed by a person | Cleared | Escalate or reject |
| 14 | Fraud check | Look for risk such as a recent mobile or address change | Cleared | Hold for review |
| 15 | Credit assessment (credit cards) | Credit report, income and repayment capacity set the limit | Limit proposed | Lower offer or reject |
| 16 | Manual review | Whoever raises a sensitive request does not also approve it | Reviewer decision | Ask for more information |
| 17 | Decide and inform | Approve or reject, with the decision recorded | Approved or Rejected | Rejected requests end here |

India: debit cards go only to savings or current account holders. For credit cards, the same RBI directions ban unsolicited issue, require a one-page Key Fact Statement with the application, and require the specific rejection reasons in writing.

US: a credit card is generally issued only on request or application. A rejected credit applicant must be notified, with reasons or the right to ask for them.

### Business logic: creation to delivery (steps 18 to 38)

#### 3. Account and card creation

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| 18 | Set up the customer and account link | Debit links to the existing account; credit gets a card account and billing cycle | Account ready | No card created |
| 19 | Decide charges | Apply fee or waiver; charge at the point policy says; reverse if no card is issued | Fee decided | Hold or waive |
| 20 | Generate card number | From the correct BIN range; unique | Number reserved | Take another |
| 21 | Set expiry and card attributes | Follow product validity and allowed usage | Attributes set | Fix product setup |
| 22 | Create security values | Only the bank's secure hardware (HSM) creates them | Values ready | Do not continue |
| 23 | Create the card record | Linked to the right customer and account | Inactive card | Undo partial records |
| 24 | Set default limits and controls | Within product maximums and regulation | Controls set | Use the safest setting |
| 25 | Set up green PIN | Customer sets it digitally (green PIN) after delivery; no PIN is mailed | PIN pending | Card cannot use PIN until set |

#### 4. Production

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| 26 | Add to production batch | Only approved, inactive cards; respect cut-off time and priority | Batch created | Next batch |
| 27 | Prepare chip and print data | Matches the product design and chip profile | Data ready | Correct setup |
| 28 | Send to card bureau | Encrypted; each batch counted and sent once | In production | Resend safely |
| 29 | Bureau confirms receipt | Counts match; rejects are listed | Accepted records | Correct and resend |
| 30 | Make the card | Load chip, write stripe, print name and details | Card made | Remake |
| 31 | Quality check | Faulty cards are destroyed and logged | Produced | Remake |
| 32 | Pack | Card matches letter and address; no PIN is included | Packed | Hold batch |
| 33 | Reconcile | Ordered = produced + failed; blank stock accounted for | Batch closed | Investigate |

#### 5. Delivery

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| 34 | Dispatch by courier, post or to branch | Verified address or chosen branch; tracking for each card | Dispatched | Keep in secure storage |
| 35 | Tell the customer | Send tracking; never send full card number or PIN | Customer informed | Retry message |
| 36 | Track | Status follows courier updates | Current status | Follow up with courier |
| 37 | Hand over | Recipient or branch collector is verified and recorded | Delivered | Do not hand over |
| 38 | Handle failed delivery | Limited retries; verify any new address; destroy after the holding period | Redispatched or destroyed | Operations case |

Instant issuance: a branch that prints cards on the spot follows the same checks, with steps 26 to 38 replaced by printing, stock control and verified handover.

### Business logic: activation to closure (steps 39 to 47)

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| 39 | Customer starts activation (app, net banking, ATM, phone, branch) | Card belongs to them and is not closed or expired | Activation started | Route to support |
| 40 | Verify the customer | One-time password or other strong check; limited attempts | Verified | Lock and recover |
| 41 | Set PIN | Meets PIN policy; entered only on a secure screen or device; staff never see it | PIN set | Try again within limits |
| 42 | Activate | Only after required checks; repeating the request changes nothing | Active | Stays inactive |
| 43 | Update bank and network systems | All systems agree on the card's status | In sync | Retry, then raise a case |
| 44 | Confirm and offer controls | Customer is told and can set limits and usage | Controls saved | Keep defaults |
| 45 | Follow up non-activation | Remind; apply the product's deadline | Activated or closed | Close per policy |
| 46 | First use | Approve only if status, security, limits and funds or credit pass | Approved or declined | Show reason; support |
| 47 | Close the request | Fees settled, records complete, retention period set | Request completed | Stays open for operations |

India, credit cards: if not activated within 30 days of issue, the bank needs OTP consent from the customer. Without it, the account is closed at no cost within seven working days of asking.

India, default usage (step 24): RBI's January 2020 circular enables new cards only for ATM and shop use within India, and customers switch on the rest. Prepaid gift and mass transit cards are not bound by it. Confirm with compliance which current direction now carries this rule.

US, debit cards: an unsolicited card must arrive unvalidated until the consumer asks and is verified.

### Recovery, replacement, reissue and renewal

These journeys start from an existing card and reuse the production, delivery and activation steps of a new card.

A lost or stolen card is always blocked first, before any new card is discussed.

| Point | Replacement | Reissue | Renewal |
|---|---|---|---|
| Why | Card damaged or faulty | Card lost, stolen, misused, not received, or details changed | Card is expiring |
| Who starts | Customer or bank | Customer or bank | Bank |
| Card number | Usually same | New if at risk; policy decides for detail changes | Usually same |
| Expiry and security values | New | New | New |
| PIN | Can often stay if number is unchanged | New if number changes | Can often stay if number is unchanged |
| Old card | Closed when new one is activated | Blocked at once if at risk | Works until new one is activated or it expires |

Banks use these words differently. For example, RBI's directions count lost and blocked cards under replacement. Confirm your bank's definitions.

### Recovery journey (steps C1 to C12)

Recovery protects the customer first, then restores access or sends them to a new card.

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| C1 | Problem is reported by the customer or detected by the bank | Reporting is open at all times through several channels | Case opened | Offer another channel |
| C2 | Verify the person | Strong enough to stop impostors, without delaying a protective block | Identity checked | Protect the card, then verify further |
| C3 | Classify the problem | Misplaced, lost, stolen, fraud, PIN issue, captured by ATM, damaged or not received | Action chosen | Treat as the riskier case |
| C4 | Lock or block | Misplaced: temporary lock. Lost, stolen or fraud: permanent block immediately | Locked or Hotlisted | Escalate urgently |
| C5 | Update switch, network and phone wallets | Every channel refuses the blocked card | Systems in sync | Retry and raise a case |
| C6 | Confirm to the customer | Send confirmation at once, with a reference | Customer informed | Retry by another channel |
| C7 | Review recent transactions | Customer can report ones they did not make | Dispute opened if needed | Follow the dispute process |
| C8 | Unlock a found card | Only a temporary lock, after verification | Active again | Stays locked or move to reissue |
| C9 | Recover the PIN | Forgotten: set a new green PIN. Too many tries: verify, then reset | PIN working | Keep PIN use blocked |
| C10 | Handle a captured or returned card | Return only to the verified customer if policy allows; otherwise destroy | Returned or destroyed | Hold securely |
| C11 | Choose what follows | Nothing, replacement or reissue; take consent for a new card | Next journey started | Card stays blocked |
| C12 | Close the case | Actions, times and evidence recorded | Case closed | Stays open |

A permanently blocked card is never unblocked, even if it is found.

India: RBI's directions require a lost card to be blocked immediately on being reported, 24x7 reporting channels and an immediate confirmation. When the bank itself blocks or suspends a card, it follows its approved procedure and tells the cardholder why.

### Replacement journey (steps P1 to P14)

For a card that is damaged or faulty but not at risk of misuse.

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| P1 | Customer asks for a replacement | Reason is recorded | Request opened | No replacement |
| P2 | Verify the customer | Same strength as other card changes | Verified | Stop |
| P3 | Confirm the card is not at risk | Customer still holds it or it is known destroyed | Replacement allowed | Move to recovery and reissue |
| P4 | Check eligibility | Account and card in good standing; KYC current | Eligible | Fix or reject |
| P5 | Confirm delivery address | A changed address is verified first | Address confirmed | Hold |
| P6 | Disclose fee and take consent | Waive if the fault is the bank's, per policy | Consent stored | Cannot proceed |
| P7 | Create the new card record | Linked to old card; usually same number, with new expiry or sequence number | Inactive card | Undo |
| P8 | Create new security values and set controls | HSM only; defaults follow current rules | Ready for production | Do not continue |
| P9 | Decide how the old card behaves meanwhile | Usable only if safe and policy allows | Old card status set | Block it |
| P10 | Production | Steps 26 to 33 | Produced | As new card |
| P11 | Delivery | Steps 34 to 38 | Delivered | As new card |
| P12 | Activate | Steps 39 to 44; keep the PIN only if the bank's setup supports it | New card Active | Stays inactive |
| P13 | Retire the old card | Old expiry or sequence refused; customer told to destroy it | Old card Replaced | Operations case |
| P14 | Update linked services and close | Wallets, automatic payments, fees, audit | Completed | Stays open |

### Reissue journey (steps I1 to I15)

For a card that must not continue: lost, stolen, misused, not received, or with changed name, product or network.

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| I1 | Receive the trigger | From recovery, a fraud team decision or a change request | Request opened | No reissue |
| I2 | Verify the customer | Stronger checks if contact details changed recently | Verified | Hold for review |
| I3 | Confirm the old card's state | If at risk, it is already permanently blocked | Safe to continue | Block first |
| I4 | Take consent | Explicit consent before issuing the new card | Consent stored | Card stays blocked |
| I5 | Check eligibility and fraud | Account, KYC, repeated reissues, address changes | Approved or rejected | Review or reject |
| I6 | Confirm address and details | New name needs proof; new address is verified | Details confirmed | Hold |
| I7 | Decide charges | Fee or waiver by reason | Fee decided | Hold |
| I8 | Create the new card | New number if at risk; new expiry; HSM security values | Inactive card | Undo |
| I9 | Link and carry over | Same account; limits and automatic payments by policy; add-on cards checked; prepaid balance moved | Linked | Hold issuance |
| I10 | Set controls | Start from safe defaults | Controls set | Safest setting |
| I11 | Production | Steps 26 to 33 | Produced | As new card |
| I12 | Delivery | Steps 34 to 38, with extra care after theft or fraud | Delivered | As new card |
| I13 | Activate and set PIN | Steps 39 to 44; a new number needs a new green PIN | Active | Stays inactive |
| I14 | Close the old card and update systems | Network, switch, wallets and merchant card-update services | Old card closed | Operations case |
| I15 | Close the request | Link to the original case; records complete | Completed | Stays open |

India: RBI's directions need explicit consent to replace a card that was blocked at the cardholder's request.

### Renewal journey (steps N1 to N14)

The bank starts this before a card expires, early enough for production and delivery.

| # | Step | Business rule | Result | If not met |
|---|---|---|---|---|
| N1 | Find cards nearing expiry | Run regularly with a set lead time | Renewal list | Alert operations |
| N2 | Check eligibility | Account open, KYC current, no fraud flag; policy for unused cards | Renew, hold or do not renew | Tell the customer |
| N3 | Choose the product | Same product; any upgrade needs explicit consent | Product set | Keep same product |
| N4 | Notify and offer to decline | The customer can say no before dispatch | Continue or declined | Declined: card ends at expiry |
| N5 | Confirm address | A changed address is verified | Address confirmed | Hold |
| N6 | Decide charges | Fee or waiver under the disclosed terms | Fee decided | Hold |
| N7 | Create the renewed card | Usually same number; new expiry and security values; new chip data | Inactive card | Undo |
| N8 | Set controls | Apply current defaults and regulation | Controls set | Safest setting |
| N9 | Production | Steps 26 to 33, planned in batches | Produced | As new card |
| N10 | Delivery | Steps 34 to 38 | Delivered | As new card |
| N11 | Activate | Steps 39 to 44; keep the PIN only if the bank's setup supports it | Renewed card Active | Stays inactive |
| N12 | Retire the old card | On activation or expiry, whichever comes first | Old card closed or expired | Operations case |
| N13 | Follow up | Remind if undelivered or not activated | Activated or closed | Apply policy |
| N14 | Update linked services and close | Wallets, automatic payments, fees, audit | Completed | Stays open |

India: RBI's directions require the chance to decline before a renewed card is sent. US: debit card rules allow a renewal or substitute without a new request, one new card for one old.

Default usage: the India contact-only default noted under step 24 applies at reissue as well as issue, so reapply it for replacement, reissue and renewal.

### Statuses, exceptions and undo actions

The request and the card each have their own status.

| Request status | Meaning | Moves to |
|---|---|---|
| Draft | Being filled in | Received, Expired, Cancelled |
| Received | Submitted | In checks, Cancelled |
| In checks | Automatic checks running | Pending customer, In review, Approved, Rejected |
| Pending customer | Waiting for information | In checks, Expired, Cancelled |
| In review | Waiting for a person | Approved, Rejected, Pending customer |
| Approved | Card being issued | Completed, Cancelled |
| Completed, Rejected, Expired, Cancelled | Final | None |

| Card status | Meaning | Moves to |
|---|---|---|
| Inactive | Created, not usable | In production, Delivered (instant issue), Closed |
| In production | With the bureau | Produced, Production failed, Closed |
| Production failed | Needs correction | In production, Closed |
| Produced | Ready to send | Dispatched, Closed |
| Dispatched | On the way | Delivered, Returned, Closed |
| Returned | Came back | Dispatched, Closed |
| Delivered | With the customer or branch handover done | Active, Closed |
| Active | Usable | Temporarily locked, Hotlisted, Replaced, Expired, Closed |
| Temporarily locked | Paused, can be unlocked | Active, Hotlisted, Closed |
| Hotlisted | Permanently blocked | Closed |
| Replaced | A newer card has taken over | Closed |
| Expired | Past its expiry date | Closed |
| Closed | Ended | None |

| Exception | What the business does | Undo |
|---|---|---|
| Customer cancels before the order goes to the card bureau | Stop the request | Close card record, reverse fee |
| Customer asks to cancel after the order goes to the card bureau | Refuse the cancellation; the card can be closed or blocked through a separate action | No undo of production; apply fee policy |
| A system does not respond | Check what happened before retrying | Nothing until the outcome is known |
| Card created but production keeps failing | Escalate to operations | Close card, reverse fee, tell customer |
| Card lost in transit | Close it; reissue with a new number | No charge unless policy says |
| Address wrong | Verify the new address | Redispatch or remake |
| Too many wrong OTP or PIN attempts | Lock and verify more strongly | Reset counter after verification |
| Not activated by the deadline | Follow product and legal rules | Close card or credit account |
| Duplicate request or double click | Return the first result | No second card or charge |

### Architecture

The journey manager decides what happens next; the other capabilities each own one business job and its data.

| Design principle | Why it matters |
|---|---|
| One owner for each status | Systems do not disagree about a card |
| Every step can be repeated safely | No duplicate cards or charges |
| Every step that creates something has an undo | A failed journey leaves nothing half done |
| Long waits are part of the design | Review, delivery and activation take days |
| Rules and limits are settings per bank and product | A new bank or card needs less new code |
| Sensitive card data stays in a protected zone | Smaller security and audit scope |

Workflow engine: the journey manager suits a tool such as Temporal. Each application is one workflow; checks and partner calls are activities; manual review, courier updates and activation are signals; deadlines are timers.

Possible reuse: your architecture file lists card, security module and token services built around transaction authorisation. Confirm with their owners whether they can also create cards, generate secure values and store card numbers for issuance.

### Controls, reports and decisions to confirm

| Control | Rule |
|---|---|
| Audit trail | Who did what, when, from where and why |
| Separation of duties | Sensitive changes need a second approver |
| Data protection | No full card number, CVV or PIN in logs, messages or workflow history |
| Reconciliation | Daily match of cards ordered, made, dispatched, delivered and charged |
| Stock control | Every blank and spoiled card is accounted for |
| Complaints and support | Staff can see status without seeing secrets |

Reports for operations: requests by status, time taken per stage, rejection reasons, production failures, returned cards, non-activated cards, fee reversals, blocks by reason, replacements, reissues and renewals due or declined.

Decide with the bank before building

- Which card types and countries come first
- Which channels can raise a request
- Eligibility, credit and cards-per-account rules
- Fee amount, when it is charged and when reversed
- Which channels offer green PIN setting (app, net banking, ATM, phone)
- Whether PIN setting also activates the card
- Cut-off times, delivery targets and holding period
- Non-activation rule for debit and prepaid cards
- Data retention periods
- Definitions of replacement, reissue and recovery
- When a number, PIN or old card carries over
- Renewal lead time and rule for unused cards
- Fees and waivers for each reason
