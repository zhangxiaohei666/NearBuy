package com.nearbuy.utils;

public interface lLock {
    boolean tryLock (long timeoutSec);
    void unLock();
}
