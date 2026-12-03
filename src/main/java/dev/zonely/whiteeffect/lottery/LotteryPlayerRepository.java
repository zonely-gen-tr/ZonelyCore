package dev.zonely.whiteeffect.lottery;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.zonely.whiteeffect.store.StorePurchaseService;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class LotteryPlayerRepository {
    static final ZoneId ZONE = ZoneId.of("Europe/Istanbul");
    private static final String SERVER_SCOPE = "AND (NOT EXISTS (SELECT 1 FROM zonely_lottery_round_servers s WHERE s.round_id=r.id) "
            + "OR EXISTS (SELECT 1 FROM zonely_lottery_round_servers s WHERE s.round_id=r.id AND s.server_id=?)) ";
    private final StorePurchaseService.Connections connections;

    LotteryPlayerRepository(StorePurchaseService.Connections connections) {
        this.connections = connections;
    }

    List<Server> servers() throws SQLException {
        List<Server> servers = new ArrayList<>();
        try (Connection db = connections.open(); PreparedStatement query = db.prepareStatement(
                "SELECT id,name FROM plugin_servers ORDER BY row_order,id"); ResultSet rows = query.executeQuery()) {
            while (rows.next()) servers.add(new Server(rows.getInt(1), rows.getString(2)));
        }
        return servers;
    }

    List<Round> rounds(int server, long now) throws SQLException {
        List<Round> rounds = new ArrayList<>();
        String sql = "SELECT id,title,ends_at,settings_json,prizes_json,discord_json,winner_count FROM zonely_lottery_rounds r "
                + "WHERE enabled=1 AND settled_at IS NULL AND ends_at>? " + SERVER_SCOPE + "ORDER BY ends_at,id";
        try (Connection db = connections.open(); PreparedStatement query = db.prepareStatement(sql)) {
            query.setLong(1, now);
            query.setInt(2, server);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) rounds.add(round(rows));
            }
        }
        return rounds;
    }

    Account account(String name) throws SQLException, Rejected {
        try (Connection db = connections.open()) {
            return account(db, name, false);
        }
    }

    private Account account(Connection db, String name, boolean lock) throws SQLException, Rejected {
        if (!name.matches("[A-Za-z0-9_]{1,16}")) throw new Rejected("account-missing");
        try (PreparedStatement query = db.prepareStatement("SELECT id,credit FROM userslist WHERE nick=? LIMIT 2"
                + (lock ? " FOR UPDATE" : ""))) {
            query.setString(1, name);
            try (ResultSet rows = query.executeQuery()) {
                if (!rows.next()) throw new Rejected("account-missing");
                Account account = new Account(rows.getLong("id"), rows.getBigDecimal("credit"));
                if (rows.next() || account.id < 1 || account.balance == null) throw new Rejected("account-missing");
                return account;
            }
        }
    }

    List<Record> records(long account, boolean wins) throws SQLException {
        List<Record> records = new ArrayList<>();
        String sql = wins
                ? "SELECT r.title,w.ticket_number,w.won_at,t.paid,w.prize FROM zonely_lottery_winners w "
                    + "JOIN zonely_lottery_rounds r ON r.id=w.round_id "
                    + "JOIN zonely_lottery_tickets t ON t.round_id=w.round_id AND t.number=w.ticket_number "
                    + "WHERE w.account_id=? ORDER BY w.won_at DESC,w.round_id DESC,w.position"
                : "SELECT r.title,t.number,t.created_at,t.paid,'' FROM zonely_lottery_tickets t "
                    + "JOIN zonely_lottery_rounds r ON r.id=t.round_id WHERE t.account_id=? ORDER BY t.created_at DESC,t.round_id DESC,t.number DESC";
        try (Connection db = connections.open(); PreparedStatement query = db.prepareStatement(sql)) {
            query.setLong(1, account);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) records.add(new Record(rows.getString(1), rows.getLong(2),
                        rows.getLong(3), rows.getBoolean(4), rows.getString(5)));
            }
        }
        return records;
    }

    Receipt enter(UUID request, String name, long roundId, int server, boolean paid, long expectedPrice,
            String resultsUrl) throws SQLException, Rejected {
        try (Connection db = connections.open()) {
            db.setAutoCommit(false);
            try {
                Round round = lockRound(db, roundId, server);
                Account account = account(db, name, true);
                Long existing = ticketForRequest(db, request, roundId, account.id);
                if (existing != null) {
                    db.rollback();
                    return new Receipt(existing, account.balance);
                }
                long now = Instant.now().getEpochSecond();
                if (round == null || round.endsAt <= now || !(paid ? round.paid : round.free)) throw new Rejected("closed");
                checkLimit(db, account.id, round, paid, now);
                BigDecimal remaining = account.balance;
                if (paid) {
                    if (round.price <= 0 || round.price != expectedPrice) throw new Rejected("price-changed");
                    remaining = account.balance.subtract(BigDecimal.valueOf(round.price));
                    if (remaining.signum() < 0) throw new Rejected("insufficient");
                }
                long number = nextTicket(db, roundId);
                if (paid) {
                    try (PreparedStatement debit = db.prepareStatement("UPDATE userslist SET credit=credit-? WHERE id=? AND credit>=?")) {
                        debit.setLong(1, round.price);
                        debit.setLong(2, account.id);
                        debit.setLong(3, round.price);
                        if (debit.executeUpdate() != 1) throw new Rejected("insufficient");
                    }
                }
                try (PreparedStatement insert = db.prepareStatement("INSERT INTO zonely_lottery_tickets "
                        + "(round_id,number,account_id,player,server_id,created_at,paid) VALUES (?,?,?,?,?,?,?)")) {
                    insert.setLong(1, roundId);
                    insert.setLong(2, number);
                    insert.setLong(3, account.id);
                    insert.setString(4, name);
                    insert.setInt(5, server);
                    insert.setLong(6, now);
                    insert.setBoolean(7, paid);
                    insert.executeUpdate();
                }
                try (PreparedStatement insert = db.prepareStatement(
                        "INSERT INTO zonely_lottery_purchase_requests (request_id,round_id,ticket_number) VALUES (?,?,?)")) {
                    insert.setString(1, request.toString());
                    insert.setLong(2, roundId);
                    insert.setLong(3, number);
                    insert.executeUpdate();
                }
                LotteryDrawRepository.queueParticipant(db, roundId, round.title, round.discord, number,
                        name, server, now, resultsUrl);
                db.commit();
                return new Receipt(number, remaining);
            } catch (SQLException | Rejected | RuntimeException failure) {
                db.rollback();
                throw failure;
            }
        }
    }

    private Round lockRound(Connection db, long round, int server) throws SQLException {
        String sql = "SELECT id,title,ends_at,settings_json,prizes_json,discord_json,winner_count FROM zonely_lottery_rounds r "
                + "WHERE id=? AND enabled=1 AND settled_at IS NULL " + SERVER_SCOPE + "FOR UPDATE";
        try (PreparedStatement query = db.prepareStatement(sql)) {
            query.setLong(1, round);
            query.setInt(2, server);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() ? round(rows) : null;
            }
        }
    }

    private Long ticketForRequest(Connection db, UUID request, long round, long account) throws SQLException {
        String sql = "SELECT q.ticket_number FROM zonely_lottery_purchase_requests q "
                + "JOIN zonely_lottery_tickets t ON t.round_id=q.round_id AND t.number=q.ticket_number "
                + "WHERE q.request_id=? AND q.round_id=? AND t.account_id=?";
        try (PreparedStatement query = db.prepareStatement(sql)) {
            query.setString(1, request.toString());
            query.setLong(2, round);
            query.setLong(3, account);
            try (ResultSet row = query.executeQuery()) {
                return row.next() ? row.getLong(1) : null;
            }
        }
    }

    private void checkLimit(Connection db, long account, Round round, boolean paid, long now) throws SQLException, Rejected {
        long midnight = Instant.ofEpochSecond(now).atZone(ZONE).toLocalDate().atStartOfDay(ZONE).toEpochSecond();
        String sql = "SELECT COUNT(*),SUM(paid=0 AND created_at>=?) FROM zonely_lottery_tickets WHERE round_id=? AND account_id=?";
        try (PreparedStatement query = db.prepareStatement(sql)) {
            query.setLong(1, midnight);
            query.setLong(2, round.id);
            query.setLong(3, account);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next() || row.getLong(1) >= round.limit) throw new Rejected("ticket-limit");
                if (!paid && row.getLong(2) > 0) throw new Rejected("free-today");
            }
        }
    }

    private long nextTicket(Connection db, long round) throws SQLException {
        try (PreparedStatement query = db.prepareStatement("SELECT COALESCE(MAX(number),0)+1 FROM zonely_lottery_tickets WHERE round_id=?")) {
            query.setLong(1, round);
            try (ResultSet row = query.executeQuery()) {
                row.next();
                return row.getLong(1);
            }
        }
    }

    private static Round round(ResultSet row) throws SQLException {
        JsonObject settings = new JsonParser().parse(row.getString("settings_json")).getAsJsonObject();
        JsonArray prizes = new JsonParser().parse(row.getString("prizes_json")).getAsJsonArray();
        JsonObject discord = new JsonParser().parse(row.getString("discord_json")).getAsJsonObject();
        List<String> names = new ArrayList<>();
        for (JsonElement prize : prizes) if (prize.isJsonPrimitive()) names.add(prize.getAsString());
        int limit = settings.has("limit") ? settings.get("limit").getAsInt() : 0;
        long price = settings.has("price") ? settings.get("price").getAsLong() : 0;
        return new Round(row.getLong("id"), row.getString("title"), row.getLong("ends_at"), limit, price,
                settings.has("free") && settings.get("free").getAsBoolean(),
                settings.has("paid") && settings.get("paid").getAsBoolean() && price > 0,
                row.getInt("winner_count"), names, discord);
    }

    static String number(long number) {
        return String.format(Locale.ROOT, "#%04d", number);
    }

    static final class Rejected extends Exception {
        final String key;
        Rejected(String key) { this.key = key; }
    }

    static final class Account {
        final long id;
        final BigDecimal balance;
        Account(long id, BigDecimal balance) {
            this.id = id;
            this.balance = balance;
        }
    }

    static final class Server {
        final int id;
        final String name;
        Server(int id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    static final class Round {
        final long id;
        final String title;
        final long endsAt;
        final int limit;
        final long price;
        final boolean free;
        final boolean paid;
        final int winners;
        final List<String> prizes;
        final JsonObject discord;

        Round(long id, String title, long endsAt, int limit, long price, boolean free, boolean paid,
                int winners, List<String> prizes, JsonObject discord) {
            this.id = id;
            this.title = title;
            this.endsAt = endsAt;
            this.limit = limit;
            this.price = price;
            this.free = free;
            this.paid = paid;
            this.winners = winners;
            this.prizes = prizes;
            this.discord = discord;
        }
    }

    static final class Record {
        final String title;
        final long number;
        final long time;
        final boolean paid;
        final String prize;

        Record(String title, long number, long time, boolean paid, String prize) {
            this.title = title;
            this.number = number;
            this.time = time;
            this.paid = paid;
            this.prize = prize;
        }
    }

    static final class Receipt {
        final long number;
        final BigDecimal balance;
        Receipt(long number, BigDecimal balance) {
            this.number = number;
            this.balance = balance;
        }
    }
}
