package com.example.risk.domain.model;

import java.util.List;

/** A decision, why it was made, and the rules that made it. */
public record Assessment(Decision decision, List<String> reasonCodes, String ruleSetVersion) {

  public Assessment {
    reasonCodes = List.copyOf(reasonCodes);
  }
}
