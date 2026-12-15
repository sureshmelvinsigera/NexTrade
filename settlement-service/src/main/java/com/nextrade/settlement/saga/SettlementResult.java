package com.nextrade.settlement.saga;

public enum SettlementResult {
    /** All four legs applied. */
    SETTLED,
    /** A debit failed; every attempted debit was reversed. Accounts are as before the trade. */
    REJECTED_COMPENSATED,
    /** Money or shares may be in limbo. Needs a durable retry or manual repair. Should be 0. */
    STUCK,
    /** This trade id was already handled (or is being handled). Nothing was done. */
    DUPLICATE
}
