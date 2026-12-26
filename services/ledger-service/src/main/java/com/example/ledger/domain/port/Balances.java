package com.example.ledger.domain.port;

import com.example.ledger.domain.model.Journal;
import java.util.Collection;
import java.util.Map;

/** Account balances, derived from the journals. All are debits minus credits. */
public interface Balances {

  /** Adds a journal's lines, in the transaction that inserts the journal. */
  void apply(Journal journal);

  /** By account code. Accounts without postings are at zero. */
  Map<String, Long> of(Collection<String> accountCodes);

  /** Works all balances out again from the journals. Postings wait until the transaction ends. */
  void rebuild();

  /**
   * @param unbalancedJournals journals whose debits and credits differ
   * @param wrongBalances accounts whose stored balance is not what their lines add up to
   */
  record Check(long unbalancedJournals, long wrongBalances) {

    public boolean passed() {
      return unbalancedJournals == 0 && wrongBalances == 0;
    }
  }

  /** Compares everything stored. The cost grows with the ledger. */
  Check check();
}
