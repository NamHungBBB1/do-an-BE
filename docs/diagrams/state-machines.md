# FinTeen state machines (simplified, Review 2)

Mermaid transcription of the approved draw.io figures in `Diagram/STATE-MACHINE/sm-*-simple.drawio` (English versions;
the PNGs are used in the report). Same states, transitions, labels, initial and final pseudostates.
Label syntax: `event [guard]`; `when(...)` is a change event; `after (...)` is a time event.
Line breaks inside draw.io labels are written as a single space.

## Transaction lifecycle

A payment transaction starts PENDING and ends PAID; a FAILED transaction can still become PAID if payment is confirmed late.
`purpose` says what is being paid for: `NEW` (a permanent base plan) or `ADDON` (a pack of extra slots); `RENEW` is only
kept for old rows because plans no longer expire.

```mermaid
---
title: state machine Transaction
---
stateDiagram-v2
    [*] --> PENDING : buy plan, buy add-on
    PENDING --> PAID : paymentConfirmed
    PENDING --> FAILED : cancel, linkExpired, paymentFailed
    FAILED --> PAID : paymentConfirmed
    PAID --> [*]
```

## LearnerSlot lifecycle

A learner slot is ACTIVE (UNLOCKED or temporarily LOCKED by wrong PINs) until a group closes (ARCHIVED) or the owner
wipes it (WIPED); WIPED is terminal. Wiping anonymises the row in place (name, PIN, savings goal, badge are cleared,
the code is kept but never handed out again) and bumps `token_version`, so a child token in the wild dies immediately.

```mermaid
---
title: state machine LearnerSlot
---
stateDiagram-v2
    [*] --> ACTIVE : openSlot
    state ACTIVE {
        [*] --> UNLOCKED
        UNLOCKED --> LOCKED : wrongPin [5th in a row]
        LOCKED --> UNLOCKED : after (15 min), changePin
    }
    ACTIVE --> ARCHIVED : closeGroup
    ACTIVE --> WIPED : wipeSlot
    ARCHIVED --> WIPED : wipeSlot
    WIPED --> [*]
```

## GameRun lifecycle

Each learner slot has exactly one run of the 14-day game. It starts when the learner enters the game with a savings goal set,
is pinned to the release it started on, and finishes after the last choice of day 14. A run is never reset or replayed.
There is no status column: a run is finished when `finished_at` is set.

```mermaid
---
title: state machine GameRun
---
stateDiagram-v2
    [*] --> PLAYING : startRun [goal set, current release playable]
    PLAYING --> PLAYING : choose [scenes left]
    PLAYING --> FINISHED : choose [last scene of day 14]
    FINISHED --> [*]
```

This figure replaces the RunState figure of the retired 8-chapter game and has no draw.io version yet.

## Quiz lifecycle

A quiz is created by a teacher as a DRAFT, gets published, and closes when the due date passes. Post-tests of the retired
8-chapter game are no longer created or opened (30/12/2026); the draw.io figure still shows them.

```mermaid
---
title: state machine Quiz
---
stateDiagram-v2
    [*] --> DRAFT : create
    DRAFT --> DRAFT : edit
    DRAFT --> [*] : delete
    DRAFT --> PUBLISHED : publish
    state PUBLISHED {
        [*] --> OPEN
        OPEN --> OPEN : submit [once per child]
    }
    PUBLISHED --> CLOSED : when(due date passed)
    CLOSED --> [*]
```

The draw.io figure has two final pseudostates (after `delete` and after CLOSED); Mermaid draws every top-level `[*]`
target as one node, which is equivalent in UML (final states in the same region mean the same thing).

## Content release lifecycle

The draw.io figure holds two state machines: ContentChange (a chapter draft moving through review to release) and GameRelease (a published release being current, superseded or recalled).

### ContentChange

```mermaid
---
title: state machine ContentChange
---
stateDiagram-v2
    [*] --> DRAFT : save
    DRAFT --> DRAFT : save
    DRAFT --> SUBMITTED : submit [plays to an ending]
    SUBMITTED --> DRAFT : withdraw
    SUBMITTED --> APPROVED : approve [reviewer is not the author]
    SUBMITTED --> REJECTED : return [reason given]
    REJECTED --> DRAFT : save
    APPROVED --> DRAFT : save
    APPROVED --> RELEASED : publish
    RELEASED --> [*]
```

### GameRelease

```mermaid
---
title: state machine GameRelease
---
stateDiagram-v2
    [*] --> CURRENT : publish
    CURRENT --> SUPERSEDED : newer release published, another set current
    SUPERSEDED --> CURRENT : set current again, current release recalled
    CURRENT --> RECALLED : recall [an older release exists]
    RECALLED --> [*]
```
