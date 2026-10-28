package org.egov.mdms.ledger.git;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LedgerRepositoryTest {

    @Test
    void noteIsTheBodyWithoutTheTrailerBlock() {
        String body = "Raise minimum age to 6 months\nper protocol v3\n\nLedger-Action: update\nPublished-By: alice-gh\n";
        assertThat(LedgerRepository.noteWithoutTrailers(body)).isEqualTo("Raise minimum age to 6 months\nper protocol v3");
    }

    @Test
    void bodyWithOnlyTrailersHasNoNote() {
        assertThat(LedgerRepository.noteWithoutTrailers("Ledger-Action: update\nPublished-By: a\n")).isEmpty();
        assertThat(LedgerRepository.noteWithoutTrailers("")).isEmpty();
    }
}
