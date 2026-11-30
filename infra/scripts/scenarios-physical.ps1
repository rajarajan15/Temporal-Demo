<#
  Physical card scenarios (Milestone 4). Dot-sourced by run-scenarios.ps1 after the virtual ones,
  so it shares its services, helpers and results. Every journey runs end to end through the API, the
  mocks' partner events and webhooks, exactly as the UI drives it.
#>

$demoOtp = '246810'

function New-PhysicalRequest([string]$key, [hashtable]$changes = @{}, [string]$tenant = 'bank-a') {
    $body = [ordered]@{
        cardType          = 'PHYSICAL'
        fundingType       = 'DEBIT'
        productCode       = 'PHYSICAL_DEBIT_STANDARD'
        customerRef       = "customer-$key"
        accountRef        = "account-$key"
        channel           = 'APP'
        nameRef           = 'name-1'
        addressRef        = 'address-1'
        deliveryMethod    = 'COURIER'
        disclosureVersion = 'TERMS_V1'
        consentGiven      = $true
        consentVersion    = 'CONSENT_V1'
        decisionMode      = 'AUTOMATIC'
        demoPaceSeconds   = 0
    }
    foreach ($k in $changes.Keys) { $body[$k] = $changes[$k] }
    return Invoke-Http POST "$api/v1/card-requests" @{ 'X-Tenant-Id' = $tenant; 'Idempotency-Key' = $key } $body
}

function Send-Decision([string]$key, [hashtable]$decision, [string]$kind = 'card-requests', [string]$tenant = 'bank-a') {
    return Invoke-Http POST "$api/v1/$kind/$key/approvals" @{ 'X-Tenant-Id' = $tenant } $decision
}

function Send-Operator([string]$key, [string]$action, [string]$reason = $null, [string]$kind = 'card-requests', [string]$reviewer = 'ops-1') {
    $d = @{ action = $action; reviewer = $reviewer; role = 'OPERATOR' }
    if ($reason) { $d.reasonCode = $reason }
    return Send-Decision $key $d $kind
}

function Send-Customer([string]$key, [string]$action, [string]$kind = 'card-requests', [hashtable]$extra = @{}) {
    $d = @{ action = $action; reviewer = 'customer'; role = 'CUSTOMER' }
    foreach ($k in $extra.Keys) { $d[$k] = $extra[$k] }
    return Send-Decision $key $d $kind
}

function Send-Otp([string]$key, [string]$code = $demoOtp, [string]$kind = 'card-requests') {
    return Invoke-Http POST "$api/v1/$kind/$key/otp" @{ 'X-Tenant-Id' = 'bank-a' } @{ code = $code }
}

# The demo panel's buttons: mock admin records the event and sends the webhook.
function Send-PartnerEvent([string]$requestId, [string]$type, [string]$tenant = 'bank-a') {
    return Invoke-Http POST "$mock/mock-admin/events/$tenant/$requestId" $null @{ type = $type }
}

function Set-AutoEvents([bool]$on, [string]$tenant = 'bank-a') {
    Invoke-Http PUT "$mock/mock-admin/partners/$tenant" $null @{ autoEvents = $on; delayMs = 300 } | Out-Null
}

function Wait-Pending([string]$key, [string]$reviewKind, [string]$kind = 'card-requests') {
    return Wait-Progress $key { param($p) ($null -ne $p.pendingReview -and $p.pendingReview.kind -eq $reviewKind) -or $p.finished -eq $true } 'bank-a' $kind
}

function Wait-NextEvent([string]$requestId, [string]$type) {
    $end = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $end) {
        $next = (Invoke-Http GET "$mock/mock-admin/events/bank-a/$requestId/next" $null $null).body | ConvertFrom-Json
        if (@($next.events | Where-Object { $_.type -eq $type }).Count -gt 0) { return $true }
        Start-Sleep -Milliseconds 300
    }
    return $false
}

# Bureau accepts and makes the card, courier dispatches and delivers.
function Complete-Fulfilment([string]$requestId) {
    foreach ($type in @('BUREAU_ACCEPTED', 'CARD_PRODUCED', 'DISPATCHED', 'DELIVERED')) {
        if (-not (Wait-NextEvent $requestId $type)) { throw "Event $type never became possible for $requestId" }
        Send-PartnerEvent $requestId $type | Out-Null
    }
}

# Start, OTP, PIN if asked, then keep the default controls.
function Complete-Activation([string]$key) {
    Wait-Pending $key 'ACTIVATION' | Out-Null
    Send-Customer $key 'START' | Out-Null
    Wait-Pending $key 'OTP_ENTRY' | Out-Null
    $otp = Send-Otp $key
    $p = Wait-Progress $key { param($p) $null -ne $p.pendingReview -and $p.pendingReview.kind -in @('PIN_ENTRY', 'CONTROLS') } 'bank-a'
    if ($p.pendingReview.kind -eq 'PIN_ENTRY') { Send-Customer $key 'PIN_SET' | Out-Null }
    Wait-Pending $key 'CONTROLS' | Out-Null
    Send-Customer $key 'SKIP' | Out-Null
    return $otp
}

# Amendment A11: a 13 to 19 digit run is a card number only if its Luhn check digit is valid, so
# millisecond timestamps (13 digits) are not mistaken for one. Payloads are scanned after decoding.
function Test-Luhn([string]$digits) {
    $sum = 0
    for ($i = 0; $i -lt $digits.Length; $i++) {
        $d = [int][string]$digits[$digits.Length - 1 - $i]
        if ($i % 2 -eq 1) { $d = $d * 2; if ($d -gt 9) { $d -= 9 } }
        $sum += $d
    }
    return ($sum % 10) -eq 0
}

function Find-Leaks([string]$workflowId) {
    $history = Get-HistoryJson $workflowId
    $decoded = ([regex]::Matches($history, '"data":\s*"([A-Za-z0-9+/=]+)"') | ForEach-Object {
            try { [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($_.Groups[1].Value)) } catch { '' }
        }) -join ' '
    $text = "$history $decoded"
    # A 13-digit epoch-millisecond time (2001 to 2100) is not a card number (A11, as CardNumberScanner).
    $cards = @([regex]::Matches($text, '(?<!\d)\d{13,19}(?!\d)') | Where-Object {
            (Test-Luhn $_.Value) -and -not ($_.Value.Length -eq 13 -and [int64]$_.Value -ge 978307200000 -and [int64]$_.Value -lt 4102444800000)
        } | ForEach-Object { $_.Value })
    $otp = $decoded.Contains($demoOtp) -or $history.Contains($demoOtp)
    return @{ cards = $cards; otp = $otp; decodedChars = $decoded.Length }
}

function Get-Card([string]$cardId) {
    return (Invoke-Http GET "$api/v1/cards/$cardId" @{ 'X-Tenant-Id' = 'bank-a' } $null).body | ConvertFrom-Json
}

# =====================================================================
# Milestone 4: physical cards
# =====================================================================

Test-Scenario 'tp01' 'Physical debit: wizard data, partner events by button, OTP and green PIN' {
    Reset-Mocks
    $post = New-PhysicalRequest 'tp01'
    Complete-Fulfilment 'tp01'
    $otp = Complete-Activation 'tp01'
    $p = Wait-Card 'tp01'
    $card = Get-Card $p.card.cardId
    $scan = Find-Leaks 'card-bank-a-tp01'
    $leaks = $scan.cards.Count -gt 0 -or $scan.otp -or $scan.decodedChars -eq 0
    $list = (Invoke-Http GET "$api/v1/card-requests?customerRef=customer-tp01" @{ 'X-Tenant-Id' = 'bank-a' } $null).body | ConvertFrom-Json
    $listed = @($list.items | Where-Object { $_.requestId -eq 'tp01' }).Count
    Result ($post.code -eq 201 -and $otp.code -eq 200 -and $p.status -eq 'ACTIVE' -and $p.requestStatus -eq 'COMPLETED' -and
        $card.status -eq 'ACTIVE' -and $card.pinState -eq 'SET' -and -not $leaks -and $listed -eq 1 -and $null -eq $card.fakePan) `
        "post=$($post.code) otp=$($otp.code) final=$($p.status)/$($p.requestStatus) processor=$($card.status) pin=$($card.pinState) leak=$leaks listed=$listed"
}

Test-Scenario 'tp02' 'Unsupported card types are refused; consent is never assumed' {
    $agentic = New-PhysicalRequest 'tp02a' @{ cardType = 'AGENTIC' }
    $noConsent = New-PhysicalRequest 'tp02b' @{ consentGiven = $false }
    Result ((Get-Code $agentic) -eq 'UNSUPPORTED_CARD_TYPE' -and (Get-Code $noConsent) -eq 'CONSENT_REQUIRED') `
        "agentic=$(Get-Code $agentic) noConsent=$(Get-Code $noConsent)"
}

Test-Scenario 'tp03' 'Credit, ask at every decision: lower limit offered and accepted; cancel refused at the bureau' {
    Reset-Mocks
    New-PhysicalRequest 'tp03' @{ fundingType = 'CREDIT'; productCode = 'PHYSICAL_CREDIT_STANDARD'; incomeBand = 'LOW';
        requestedLimitMinor = 300000; documentRefs = @('income-1'); decisionMode = 'ASK' } | Out-Null
    Wait-Pending 'tp03' 'KYC_REVIEW' | Out-Null; Send-Operator 'tp03' 'APPROVE' | Out-Null
    Wait-Pending 'tp03' 'SANCTIONS_REVIEW' | Out-Null; Send-Operator 'tp03' 'CLEAR' | Out-Null
    Wait-Pending 'tp03' 'FRAUD_REVIEW' | Out-Null; Send-Operator 'tp03' 'CLEAR' | Out-Null
    $credit = Wait-Pending 'tp03' 'CREDIT_DECISION'
    Send-Decision 'tp03' @{ action = 'OFFER_LOWER_LIMIT'; reviewer = 'ops-1'; role = 'OPERATOR'; limitMinor = $credit.pendingReview.recommendation.Split(':')[1] } | Out-Null
    $wrongRole = Send-Operator 'tp03' 'ACCEPT'
    Wait-Pending 'tp03' 'LIMIT_OFFER' | Out-Null; Send-Customer 'tp03' 'ACCEPT' | Out-Null
    Wait-Pending 'tp03' 'FINAL_DECISION' | Out-Null; Send-Operator 'tp03' 'APPROVE' | Out-Null
    Wait-NextEvent 'tp03' 'BUREAU_ACCEPTED' | Out-Null
    $cancel = Send-Cancel 'tp03'
    $p = (Get-Progress 'tp03').body | ConvertFrom-Json
    Result ((Get-Code $wrongRole) -eq 'ROLE_NOT_ALLOWED' -and $p.facts.approvedLimitMinor -eq '150000' -and (Get-Code $cancel) -eq 'CANNOT_CANCEL') `
        "wrongRole=$(Get-Code $wrongRole) limit=$($p.facts.approvedLimitMinor) cancel=$(Get-Code $cancel)"
}

Test-Scenario 'tp04' 'Rejection needs a reason, which the customer sees' {
    Reset-Mocks
    New-PhysicalRequest 'tp04' @{ customerRef = 'review-tp04'; decisionMode = 'AUTOMATIC' } | Out-Null
    Wait-Pending 'tp04' 'KYC_REVIEW' | Out-Null
    $noReason = Send-Operator 'tp04' 'REJECT'
    Send-Operator 'tp04' 'REJECT' 'KYC_DOCUMENTS_INVALID' | Out-Null
    $p = Wait-Card 'tp04'
    Result ((Get-Code $noReason) -eq 'REASON_REQUIRED' -and $p.requestStatus -eq 'REJECTED' -and $p.facts.rejectionReason -eq 'KYC_DOCUMENTS_INVALID' -and $null -eq $p.card) `
        "noReason=$(Get-Code $noReason) final=$($p.requestStatus) reason=$($p.facts.rejectionReason)"
}

Test-Scenario 'tp05' 'Staff-assisted request: the raiser cannot approve it' {
    Reset-Mocks
    New-PhysicalRequest 'tp05' @{ channel = 'BRANCH'; raisedBy = 'staff-7' } | Out-Null
    Wait-Pending 'tp05' 'FINAL_DECISION' | Out-Null
    $self = Send-Operator 'tp05' 'APPROVE' $null 'card-requests' 'staff-7'
    $other = Send-Operator 'tp05' 'APPROVE' $null 'card-requests' 'ops-2'
    Result ((Get-Code $self) -eq 'SELF_APPROVAL_NOT_ALLOWED' -and $other.code -eq 200) "self=$(Get-Code $self) other=$($other.code)"
}

Test-Scenario 'tp06' 'Failed delivery: one redispatch, then returned, held and destroyed' {
    Reset-Mocks
    New-PhysicalRequest 'tp06' | Out-Null
    foreach ($type in @('BUREAU_ACCEPTED', 'CARD_PRODUCED', 'DISPATCHED', 'DELIVERY_FAILED', 'DISPATCHED', 'DELIVERY_FAILED')) {
        if (-not (Wait-NextEvent 'tp06' $type)) { throw "Event $type never became possible" }
        Send-PartnerEvent 'tp06' $type | Out-Null
    }
    $p = Wait-Card 'tp06'
    $card = Get-Card $p.card.cardId
    Result ($p.status -eq 'CLOSED' -and $p.reasonCode -eq 'DELIVERY_FAILED' -and $card.status -eq 'CLOSED') `
        "final=$($p.status)/$($p.reasonCode) processor=$($card.status)"
}

Test-Scenario 'tp07' 'Lost card: blocked at once, then reissued with a new number' {
    Reset-Mocks
    Set-AutoEvents $true
    New-PhysicalRequest 'tp07' | Out-Null
    Complete-Activation 'tp07' | Out-Null
    $issued = Wait-Card 'tp07'
    $oldId = $issued.card.cardId
    $report = Invoke-Http POST "$api/v1/cards/$oldId/problems" @{ 'X-Tenant-Id' = 'bank-a'; 'Idempotency-Key' = 'tp07c' } @{ reason = 'LOST'; decisionMode = 'AUTOMATIC' }
    Wait-Pending 'tp07c' 'CASE_TRANSACTIONS' 'cases' | Out-Null
    $blocked = (Get-Card $oldId).status
    Send-Customer 'tp07c' 'ALL_MINE' 'cases' | Out-Null
    Wait-Pending 'tp07c' 'CASE_NEXT' 'cases' | Out-Null
    Send-Customer 'tp07c' 'REISSUE' 'cases' | Out-Null
    $case = Wait-Progress 'tp07c' { param($p) $p.finished -eq $true } 'bank-a' 'cases'
    Complete-Activation 'tp07c-ri' | Out-Null
    $reissue = Wait-Card 'tp07c-ri'
    $old = Get-Card $oldId
    $new = Get-Card $reissue.card.cardId
    Set-AutoEvents $false
    Result ($report.code -eq 201 -and $blocked -eq 'BLOCKED' -and $case.requestStatus -eq 'COMPLETED' -and $reissue.status -eq 'ACTIVE' -and
        $old.status -eq 'CLOSED' -and $new.status -eq 'ACTIVE' -and $new.replaces -eq $oldId) `
        "report=$($report.code) blockedAtOnce=$blocked case=$($case.requestStatus) reissue=$($reissue.status) old=$($old.status) new=$($new.status)"
}

Test-Scenario 'tp08' 'Renewal check finds an expiring card; the old one closes on activation' {
    Reset-Mocks
    Set-AutoEvents $true
    New-PhysicalRequest 'tp08' | Out-Null
    Complete-Activation 'tp08' | Out-Null
    $issued = Wait-Card 'tp08'
    $oldId = $issued.card.cardId
    Invoke-Http POST "$mock/mock-admin/cards/bank-a/$oldId/first-use" $null $null | Out-Null
    Invoke-Http POST "$mock/mock-admin/cards/bank-a/$oldId/expire-soon" $null @{ inSeconds = 3600 } | Out-Null
    $check = Invoke-Http POST "$api/v1/renewals/check" @{ 'X-Tenant-Id' = 'bank-a'; 'Idempotency-Key' = 'tp08run' } @{ decisionMode = 'AUTOMATIC' }
    $run = Wait-Progress 'tp08run' { param($p) $p.finished -eq $true } 'bank-a' 'renewals'
    $renewalId = $run.facts.renewalRequests
    Wait-Pending $renewalId 'RENEWAL_OFFER' | Out-Null
    Send-Customer $renewalId 'CONTINUE' | Out-Null
    Complete-Activation $renewalId | Out-Null
    $renewal = Wait-Card $renewalId
    $old = Get-Card $oldId
    $again = Invoke-Http POST "$api/v1/renewals/check" @{ 'X-Tenant-Id' = 'bank-a'; 'Idempotency-Key' = 'tp08run2' } @{ decisionMode = 'AUTOMATIC' }
    $run2 = Wait-Progress 'tp08run2' { param($p) $p.finished -eq $true } 'bank-a' 'renewals'
    Set-AutoEvents $false
    Result ($check.code -eq 201 -and $run.facts.started -eq '1' -and $renewal.status -eq 'ACTIVE' -and $old.status -eq 'CLOSED' -and $run2.facts.found -eq '0') `
        "check=$($check.code) started=$($run.facts.started) renewal=$($renewal.status) old=$($old.status) secondCheckFound=$($run2.facts.found)"
}

Test-Scenario 'tp09' 'Worker dies while preparing print data: the heartbeat lets the retry resume' {
    Reset-Mocks
    New-PhysicalRequest 'tp09' | Out-Null
    Wait-Progress 'tp09' { param($p) (Get-StepState $p 'preparePrintData') -eq 'RUNNING' } 'bank-a' | Out-Null
    Start-Sleep -Milliseconds 900
    Stop-ServiceProcess 'worker'
    Start-Sleep -Seconds 7
    Start-Worker 'worker'
    $ready = Wait-NextEvent 'tp09' 'BUREAU_ACCEPTED'
    $events = Get-Events 'card-bank-a-tp09'
    $scheduled = @($events | Where-Object { $_.eventType -match 'ACTIVITY_TASK_SCHEDULED' -and $_.activityTaskScheduledEventAttributes.activityType.name -eq 'PreparePrintData' })
    $started = @($events | Where-Object { $_.eventType -match 'ACTIVITY_TASK_STARTED' -and [int]$_.activityTaskStartedEventAttributes.attempt -ge 2 })
    $chunks = (Get-Counters 'bank-a').calls.'bureau/printData'
    Result ($ready -and $scheduled.Count -eq 1 -and $started.Count -ge 1 -and $chunks -lt 10) `
        "resumed=$ready scheduledOnce=$($scheduled.Count -eq 1) retried=$($started.Count) chunkCalls=$chunks"
}

Test-Scenario 'tp10' 'ATM captures a card: the bank opens a case; destroyed, card stays blocked' {
    Reset-Mocks
    Set-AutoEvents $true
    New-PhysicalRequest 'tp10' | Out-Null
    Complete-Activation 'tp10' | Out-Null
    $issued = Wait-Card 'tp10'
    $cardId = $issued.card.cardId
    Set-AutoEvents $false
    Invoke-Http POST "$mock/mock-admin/cards/bank-a/$cardId/atm-capture" $null $null | Out-Null
    $end = (Get-Date).AddSeconds(30)
    $caseId = $null
    while (-not $caseId -and (Get-Date) -lt $end) {
        $list = (Invoke-Http GET "$api/v1/card-requests?journey=RECOVERY&customerRef=customer-tp10" @{ 'X-Tenant-Id' = 'bank-a' } $null).body | ConvertFrom-Json
        $caseId = @($list.items)[0].requestId
        if (-not $caseId) { Start-Sleep -Milliseconds 500 }
    }
    Wait-Pending $caseId 'CASE_CAPTURED' 'cases' | Out-Null
    $locked = (Get-Card $cardId).status
    Send-Operator $caseId 'DESTROY' $null 'cases' | Out-Null
    Wait-Pending $caseId 'CASE_NEXT' 'cases' | Out-Null
    Send-Customer $caseId 'NOTHING' 'cases' | Out-Null
    $case = Wait-Progress $caseId { param($p) $p.finished -eq $true } 'bank-a' 'cases'
    Result ($null -ne $caseId -and $locked -eq 'TEMP_LOCKED' -and $case.status -eq 'BLOCKED') "case=$caseId lockedFirst=$locked final=$($case.status)"
}

Test-Scenario 'tp13' 'Close a card; then a second card on the same account is not a duplicate' {
    Reset-Mocks
    Set-AutoEvents $true
    $same = @{ customerRef = 'customer-tp13'; accountRef = 'account-tp13' }
    New-PhysicalRequest 'tp13' $same | Out-Null
    Complete-Activation 'tp13' | Out-Null
    $issued = Wait-Card 'tp13'
    $cardId = $issued.card.cardId
    Invoke-Http POST "$api/v1/cards/$cardId/problems" @{ 'X-Tenant-Id' = 'bank-a'; 'Idempotency-Key' = 'tp13c' } @{ reason = 'CLOSE_REQUESTED' } | Out-Null
    $case = Wait-Progress 'tp13c' { param($p) $p.finished -eq $true } 'bank-a' 'cases'
    $closed = (Get-Card $cardId).status
    New-PhysicalRequest 'tp13b' $same | Out-Null
    Complete-Activation 'tp13b' | Out-Null
    $second = Wait-Card 'tp13b'
    Set-AutoEvents $false
    Result ($case.requestStatus -eq 'COMPLETED' -and $closed -eq 'CLOSED' -and $second.status -eq 'ACTIVE') `
        "case=$($case.requestStatus)/$($case.reasonCode) card=$closed second=$($second.status)/$($second.reasonCode)"
}

Test-Scenario 'tp14' 'Not received while in transit: the running journey is superseded, then reissued' {
    Reset-Mocks
    New-PhysicalRequest 'tp14' | Out-Null
    foreach ($type in @('BUREAU_ACCEPTED', 'CARD_PRODUCED', 'DISPATCHED')) {
        if (-not (Wait-NextEvent 'tp14' $type)) { throw "Event $type never became possible" }
        Send-PartnerEvent 'tp14' $type | Out-Null
    }
    $transit = Wait-Progress 'tp14' { param($p) (Get-StepState $p 'trackShipment') -eq 'WAITING' }
    $oldId = $transit.card.cardId
    Invoke-Http POST "$api/v1/cards/$oldId/problems" @{ 'X-Tenant-Id' = 'bank-a'; 'Idempotency-Key' = 'tp14c' } @{ reason = 'NOT_RECEIVED'; decisionMode = 'AUTOMATIC' } | Out-Null
    $stopped = Wait-Card 'tp14'
    Wait-Pending 'tp14c' 'CASE_TRANSACTIONS' 'cases' | Out-Null
    Send-Customer 'tp14c' 'ALL_MINE' 'cases' | Out-Null
    Wait-Pending 'tp14c' 'CASE_NEXT' 'cases' | Out-Null
    Send-Customer 'tp14c' 'REISSUE' 'cases' | Out-Null
    Complete-Fulfilment 'tp14c-ri'
    Complete-Activation 'tp14c-ri' | Out-Null
    $new = Wait-Card 'tp14c-ri'
    Result ($stopped.reasonCode -eq 'SUPERSEDED_BY_RECOVERY' -and $new.status -eq 'ACTIVE' -and (Get-Card $new.card.cardId).replaces -eq $oldId) `
        "stopped=$($stopped.status)/$($stopped.reasonCode) new=$($new.status)/$($new.reasonCode)"
}

Test-Scenario 'tp11' 'Reconciliation treats later lifecycle changes as expected' {
    $post = Invoke-Http POST "$api/v1/reconciliations" @{ 'X-Tenant-Id' = 'bank-a'; 'Idempotency-Key' = 'rp11' } @{ pageSize = 50 }
    $run = Wait-Reconciliation 'rp11'
    $mismatches = @($run.report.discrepancies | Where-Object { $_.type -eq 'STATUS_MISMATCH' }).Count
    Result ($post.code -eq 201 -and $run.status -eq 'COMPLETED' -and $mismatches -eq 0) "status=$($run.status) mismatches=$mismatches"
}

Test-Scenario 'tp12' 'Renewal schedule exists, created paused' {
    $json = (& $temporal schedule describe -s renewal-check-bank-a --address $address -o json 2>$null) -join "`n"
    $paused = $json -match '"paused"\s*:\s*true'
    Result ($paused) "paused=$paused"
}
