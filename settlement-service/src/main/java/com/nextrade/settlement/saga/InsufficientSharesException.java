package com.nextrade.settlement.saga;

/** Business failure: the account does not hold enough shares. Never retried. */
public class InsufficientSharesException extends RuntimeException {
    public InsufficientSharesException(String message) {
        super(message);
    }
}
