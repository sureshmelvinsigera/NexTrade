package com.nextrade.settlement.saga;

/** Business failure: the account cannot cover the cash debit. Never retried. */
public class InsufficientFundsException extends RuntimeException {
    public InsufficientFundsException(String message) {
        super(message);
    }
}
