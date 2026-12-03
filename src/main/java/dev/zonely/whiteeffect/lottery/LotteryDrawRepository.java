package dev.zonely.whiteeffect.lottery;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.zonely.whiteeffect.store.StorePurchaseService;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LotteryDrawRepository {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TOKEN = Pattern.compile("\\{[a-z]+\\}");
    private static final String SERVER_SCOPE = "AND (NOT EXISTS (SELECT 1 FROM zonely_lottery_round_servers s WHERE s.round_id=r.id) "
            + "OR EXISTS (SELECT 1 FROM zonely_lottery_round_servers s WHERE s.round_id=r.id AND s.server_id=?)) ";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
            .withZone(ZoneId.of("Europe/Istanbul"));
    private final StorePurchaseService.Connections connections;

    LotteryDrawRepository(StorePurchaseService.Connections connections) {
        this.connections = connections;
    }

    List<Long> dueRounds(int server, long now) throws SQLException {
        String sql = "SELECT id FROM zonely_lottery_rounds r WHERE enabled=1 AND settled_at IS NULL AND ends_at<=? "
                + SERVER_SCOPE + "ORDER BY ends_at,id LIMIT 12";
        try (Connection db = connections.open(); PreparedStatement query = db.prepareStatement(sql)) {
            query.setLong(1, now);
            query.setInt(2, server);
            try (ResultSet rows = query.executeQuery()) {
                List<Long> ids = new ArrayList<>();
                while (rows.next()) ids.add(rows.getLong("id"));
                return ids;
            }
        }
    }

    boolean settle(long id, int server, long now, String resultsUrl) throws SQLException {
        try (Connection db = connections.open()) {
            db.setAutoCommit(false);
            try {
                Round round = lockRound(db, id, server, now);
                if (round == null) {
                    db.rollback();
                    return false;
                }
                List<Ticket> tickets = tickets(db, id);
                Collections.shuffle(tickets, RANDOM);
                Set<Long> accounts = new HashSet<>();
                int position = 0;
                for (Ticket ticket : tickets) {
                    if (position == round.limit) break;
                    if (!accounts.add(ticket.account)) continue;
                    int rank = ++position;
                    String prize = rank <= round.prizes.size() ? round.prizes.get(rank - 1).getAsString() : "–";
                    insertWinner(db, id, rank, now, ticket, prize);
                    String webhook = string(round.discord, "announcementUrl");
                    if (!webhook.isEmpty()) {
                        JsonObject templates = round.discord.getAsJsonObject("templates");
                        String template = templates == null ? "" : string(templates, "winner");
                        if (template.isEmpty()) template = "{lottery} · {player} · {ticket} · {prize}";
                        enqueue(db, id, "winner", rank, server, now, render(template, round, ticket, prize, now, resultsUrl));
                    }
                }
                try (PreparedStatement save = db.prepareStatement("UPDATE zonely_lottery_rounds SET settled_at=? WHERE id=?")) {
                    save.setLong(1, now);
                    save.setLong(2, id);
                    save.executeUpdate();
                }
                db.commit();
                return true;
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        }
    }

    private Round lockRound(Connection db, long id, int server, long now) throws SQLException {
        String sql = "SELECT title, winner_count, prizes_json, discord_json FROM zonely_lottery_rounds r "
                + "WHERE id=? AND enabled=1 AND settled_at IS NULL AND ends_at<=? "
                + SERVER_SCOPE + "FOR UPDATE";
        try (PreparedStatement query = db.prepareStatement(sql)) {
            query.setLong(1, id);
            query.setLong(2, now);
            query.setInt(3, server);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) return null;
                JsonParser parser = new JsonParser();
                return new Round(row.getString("title"), Math.max(0, Math.min(12, row.getInt("winner_count"))),
                        parser.parse(row.getString("prizes_json")).getAsJsonArray(),
                        parser.parse(row.getString("discord_json")).getAsJsonObject());
            }
        }
    }

    private List<Ticket> tickets(Connection db, long round) throws SQLException {
        try (PreparedStatement query = db.prepareStatement("SELECT number,account_id,player FROM zonely_lottery_tickets WHERE round_id=?")) {
            query.setLong(1, round);
            try (ResultSet rows = query.executeQuery()) {
                List<Ticket> tickets = new ArrayList<>();
                while (rows.next()) tickets.add(new Ticket(rows.getLong("number"), rows.getLong("account_id"), rows.getString("player")));
                return tickets;
            }
        }
    }

    private void insertWinner(Connection db, long round, int rank, long now, Ticket ticket, String prize) throws SQLException {
        String sql = "INSERT INTO zonely_lottery_winners (round_id,position,ticket_number,account_id,player,prize,won_at) VALUES (?,?,?,?,?,?,?)";
        try (PreparedStatement insert = db.prepareStatement(sql)) {
            insert.setLong(1, round);
            insert.setInt(2, rank);
            insert.setLong(3, ticket.number);
            insert.setLong(4, ticket.account);
            insert.setString(5, ticket.player);
            insert.setString(6, prize.length() <= 255 ? prize : prize.substring(0, 255));
            insert.setLong(7, now);
            insert.executeUpdate();
        }
    }

    static void queueParticipant(Connection db, long roundId, String title, JsonObject discord, long ticketNumber,
            String player, int server, long now, String resultsUrl) throws SQLException {
        if (string(discord, "participantUrl").isEmpty()) return;
        JsonObject templates = discord.getAsJsonObject("templates");
        String template = templates == null ? "" : string(templates, "participant");
        if (template.isEmpty()) template = "{lottery} · {player} · {ticket}";
        Round round = new Round(title, 0, new JsonArray(), discord);
        Ticket ticket = new Ticket(ticketNumber, 0, player);
        enqueue(db, roundId, "participant", ticketNumber, server, now, render(template, round, ticket, "", now, resultsUrl));
    }

    private static void enqueue(Connection db, long round, String kind, long eventKey, int server, long now, String content) throws SQLException {
        String sql = "INSERT INTO zonely_lottery_discord_queue (round_id,kind,event_key,server_id,content,due_at) VALUES (?,?,?,?,?,?)";
        try (PreparedStatement insert = db.prepareStatement(sql)) {
            insert.setLong(1, round);
            insert.setString(2, kind);
            insert.setLong(3, eventKey);
            insert.setInt(4, server);
            insert.setString(5, content);
            insert.setLong(6, now);
            insert.executeUpdate();
        }
    }

    Job claim(int server, long now) throws SQLException {
        String sql = "SELECT q.id,q.kind,q.content,r.discord_json FROM zonely_lottery_discord_queue q "
                + "JOIN zonely_lottery_rounds r ON r.id=q.round_id WHERE q.status='pending' AND q.due_at<=? "
                + "AND (q.server_id=? OR (q.server_id=0 " + SERVER_SCOPE + ")) ORDER BY q.id LIMIT 1";
        try (Connection db = connections.open(); PreparedStatement select = db.prepareStatement(sql)) {
            select.setLong(1, now);
            select.setInt(2, server);
            select.setInt(3, server);
            try (ResultSet row = select.executeQuery()) {
                if (!row.next()) return null;
                JsonObject discord = new JsonParser().parse(row.getString("discord_json")).getAsJsonObject();
                String key = "participant".equals(row.getString("kind")) ? "participantUrl" : "announcementUrl";
                Job job = new Job(row.getLong("id"), string(discord, key), row.getString("content"));
                try (PreparedStatement update = db.prepareStatement("UPDATE zonely_lottery_discord_queue SET status='sending' WHERE id=? AND status='pending'")) {
                    update.setLong(1, job.id);
                    return update.executeUpdate() == 1 ? job : null;
                }
            }
        }
    }

    void finish(long id, String status, long time) throws SQLException {
        try (Connection db = connections.open(); PreparedStatement update = db.prepareStatement(
                "UPDATE zonely_lottery_discord_queue SET status=?,due_at=? WHERE id=? AND status='sending'")) {
            update.setString(1, status);
            update.setLong(2, time);
            update.setLong(3, id);
            update.executeUpdate();
        }
    }

    private static String render(String template, Round round, Ticket ticket, String prize, long now, String url) {
        Matcher found = TOKEN.matcher(template);
        StringBuffer result = new StringBuffer();
        while (found.find()) {
            String value;
            switch (found.group()) {
                case "{lottery}": value = round.title; break;
                case "{servers}": value = string(round.discord, "serverLabel"); break;
                case "{player}": value = ticket.player; break;
                case "{ticket}": value = String.format(Locale.ROOT, "#%04d", ticket.number); break;
                case "{prize}": value = prize; break;
                case "{date}": value = DATE.format(Instant.ofEpochSecond(now)); break;
                case "{url}": value = url; break;
                default: value = found.group();
            }
            found.appendReplacement(result, Matcher.quoteReplacement(value));
        }
        return found.appendTail(result).toString();
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static final class Round {
        final String title;
        final int limit;
        final JsonArray prizes;
        final JsonObject discord;

        Round(String title, int limit, JsonArray prizes, JsonObject discord) {
            this.title = title;
            this.limit = limit;
            this.prizes = prizes;
            this.discord = discord;
        }
    }

    private static final class Ticket {
        final long number;
        final long account;
        final String player;

        Ticket(long number, long account, String player) {
            this.number = number;
            this.account = account;
            this.player = player;
        }
    }

    static final class Job {
        final long id;
        final String url;
        final String content;

        Job(long id, String url, String content) {
            this.id = id;
            this.url = url;
            this.content = content;
        }
    }
}
