package com.example.risk.domain.model;

/** In order of severity. */
public enum Decision {
  APPROVE,
  /** A risk analyst decides. */
  REVIEW,
  DECLINE
}
