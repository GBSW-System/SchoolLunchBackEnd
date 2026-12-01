package com.mirukusora26.slbe.neis;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** 같은 SLBE DB를 사용하는 모든 인스턴스의 나이스 호출량과 진행 중 호출 수를 제한한다. */
@Repository
public class NeisRequestBudget {
    private final JdbcTemplate jdbc;

    public NeisRequestBudget(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public UUID begin() {
        jdbc.query("SELECT pg_advisory_xact_lock(834209571625)", row -> {});
        jdbc.update("DELETE FROM neis_request_budget WHERE started_at <= clock_timestamp() - interval '1 minute'");
        boolean allowed = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT count(*) < 120 AND
                    count(*) FILTER (WHERE NOT finished AND started_at > clock_timestamp() - interval '20 seconds') < 4
                    FROM neis_request_budget
                """, Boolean.class));
        if (!allowed) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "나이스 조회 한도에 도달했습니다.");
        var ticket = UUID.randomUUID();
        jdbc.update("INSERT INTO neis_request_budget (ticket) VALUES (?)", ticket);
        return ticket;
    }

    public void finish(UUID ticket) {
        jdbc.update("UPDATE neis_request_budget SET finished = true WHERE ticket = ?", ticket);
    }
}
