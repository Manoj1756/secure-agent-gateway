package com.manoj.agentgateway.model;

/**
 * How dangerous a tool is. SENSITIVE tools always need a human to approve
 * each call, even when the caller has the required role.
 */
public enum Sensitivity {
    NORMAL,
    SENSITIVE
}
