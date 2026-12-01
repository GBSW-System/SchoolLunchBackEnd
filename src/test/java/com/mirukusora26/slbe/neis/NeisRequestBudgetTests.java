package com.mirukusora26.slbe.neis;

import com.mirukusora26.slbe.IsolatedDatabaseTest;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@IsolatedDatabaseTest
class NeisRequestBudgetTests {
    @Autowired NeisRequestBudget budget;
    @Autowired JdbcTemplate jdbc;

    @Test
    void leasesLimitOngoingCallsAndFinishingOneReleasesCapacity() {
        var tickets = new ArrayList<UUID>();
        try {
            for (int i = 0; i < 4; i++) tickets.add(budget.begin());
            assertThat(assertThrows(ResponseStatusException.class, () -> budget.begin()).getStatusCode())
                    .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            budget.finish(tickets.getFirst());
            tickets.add(budget.begin());
        } finally {
            tickets.forEach(ticket -> jdbc.update("DELETE FROM neis_request_budget WHERE ticket = ?", ticket));
        }
    }
}
