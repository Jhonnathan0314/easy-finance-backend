package com.easyfinance.receivables.domain;

/** What an ALREADY_RECORDED_ELSEWHERE movement points to: an Easy Finance record (checked to exist) or an external document (taken as stated). */
public enum CashReferenceKind { EF_EXPENSE, EF_INCOME, EXTERNAL_DOCUMENT }
