package com.fintech.ledger.enums;

public enum SubscriptionStatus {

    TRIALING,    // within the free trial window — not yet billed
    ACTIVE,      // paid and in good standing
    PAST_DUE,    // billing failed — still active during grace period
    SUSPENDED,   // access revoked after too many billing failures
    CANCELLED,   // owner cancelled — active until period end
    TERMINATED
}
