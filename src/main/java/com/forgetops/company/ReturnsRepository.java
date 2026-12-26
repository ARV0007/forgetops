package com.forgetops.company;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Day 17: the returns desk's own table. */
@Repository
public class ReturnsRepository {

    public record ReturnRequest(UUID id, String customerRef, String orderRef, String reason, String pickupAddress) {
        String text() {
            return orderRef + ": " + reason + " | pick up at " + pickupAddress;
        }
    }

    private final JdbcClient jdbc;

    public ReturnsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(ReturnRequest r) {
        jdbc.sql("insert into company_return_request (id, customer_ref, order_ref, reason, pickup_address) values (:id, :c, :o, :r, :a)")
                .param("id", r.id()).param("c", r.customerRef()).param("o", r.orderRef()).param("r", r.reason())
                .param("a", r.pickupAddress()).update();
    }

    public List<ReturnRequest> all() {
        return jdbc.sql("select * from company_return_request order by id").query((rs, n) -> new ReturnRequest(
                rs.getObject("id", UUID.class), rs.getString("customer_ref"), rs.getString("order_ref"), rs.getString("reason"),
                rs.getString("pickup_address"))).list();
    }

    public void update(ReturnRequest r) {
        jdbc.sql("update company_return_request set reason = :r, pickup_address = :a where id = :id")
                .param("r", r.reason()).param("a", r.pickupAddress()).param("id", r.id()).update();
    }

    public int delete(Collection<UUID> ids) {
        return ids.isEmpty() ? 0 : jdbc.sql("delete from company_return_request where id in (:ids)").param("ids", ids).update();
    }
}
