package dev.zonely.whiteeffect.website;

import dev.zonely.whiteeffect.store.StorePurchaseService;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

final class WebsiteRepository {
    private final StorePurchaseService.Connections connections;

    WebsiteRepository(StorePurchaseService.Connections connections) {
        this.connections = connections;
    }

    List<Announcement> announcements(int offset, int limit) throws SQLException {
        String sql = "SELECT b.id, b.title, b.created_at FROM broadcasts b JOIN userslist u ON u.id = b.userid "
                + "ORDER BY b.created_at DESC, b.id DESC LIMIT ? OFFSET ?";
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, limit);
            statement.setInt(2, offset);
            try (ResultSet rows = statement.executeQuery()) {
                List<Announcement> result = new ArrayList<>();
                while (rows.next()) {
                    result.add(new Announcement(rows.getInt("id"), rows.getString("title"), rows.getString("created_at")));
                }
                return result;
            }
        }
    }

    String announcementBody(int id) throws SQLException {
        String sql = "SELECT b.content FROM broadcasts b JOIN userslist u ON u.id = b.userid WHERE b.id = ?";
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    List<Application> applications(String username, int offset, int limit) throws SQLException {
        boolean review = username == null;
        try (Connection connection = connections.open()) {
            int user = review ? 0 : account(connection, username);
            String sql = "SELECT aa.id, a.title, u.nick, aa.created_at, aa.status, LEFT(aa.reason, 4096) AS reason "
                    + "FROM (SELECT MAX(id) AS id FROM appeal_answers "
                    + (review ? "" : "WHERE userid = ? ")
                    + "GROUP BY appeal_id, userid) latest "
                    + "JOIN appeal_answers aa ON aa.id = latest.id JOIN appeals a ON a.id = aa.appeal_id "
                    + "JOIN userslist u ON u.id = aa.userid "
                    + (review ? "WHERE (aa.status = 'pending' OR aa.status IS NULL) " : "")
                    + "ORDER BY aa.id DESC LIMIT ? OFFSET ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                int index = 1;
                if (!review) statement.setInt(index++, user);
                statement.setInt(index++, limit);
                statement.setInt(index, offset);
                try (ResultSet rows = statement.executeQuery()) {
                    List<Application> result = new ArrayList<>();
                    while (rows.next()) {
                        result.add(new Application(rows.getInt("id"), rows.getString("title"), rows.getString("nick"),
                                rows.getString("created_at"), rows.getString("status"), rows.getString("reason")));
                    }
                    return result;
                }
            }
        }
    }

    List<Answer> answers(int id) throws SQLException {
        String sql = "SELECT LEFT(q.question, 1024) AS question, LEFT(a.answer, 4096) AS answer "
                + "FROM appeal_answers selected JOIN appeal_answers a "
                + "ON a.appeal_id = selected.appeal_id AND a.userid = selected.userid "
                + "JOIN appeal_questions q ON q.id = a.question_id AND q.appeal_id = a.appeal_id "
                + "WHERE selected.id = ? AND (selected.status = 'pending' OR selected.status IS NULL) "
                + "AND (a.status = 'pending' OR a.status IS NULL) "
                + "AND NOT EXISTS (SELECT 1 FROM appeal_answers newer WHERE newer.appeal_id = a.appeal_id "
                + "AND newer.userid = a.userid AND newer.question_id = a.question_id AND newer.id > a.id) "
                + "AND NOT EXISTS (SELECT 1 FROM appeal_answers newer WHERE newer.appeal_id = selected.appeal_id "
                + "AND newer.userid = selected.userid AND newer.id > selected.id) "
                + "ORDER BY q.row_order, q.id";
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                List<Answer> result = new ArrayList<>();
                while (rows.next()) result.add(new Answer(rows.getString("question"), rows.getString("answer")));
                return result;
            }
        }
    }

    boolean reply(int id, boolean approved, String reason) throws SQLException {
        try (Connection connection = connections.open()) {
            connection.setAutoCommit(false);
            try {
                boolean saved = updatePending(connection, id, approved, reason);
                connection.commit();
                return saved;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    private boolean updatePending(Connection connection, int id, boolean approved, String reason) throws SQLException {
        int form;
        int user;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT a.appeal_id, a.userid FROM appeal_answers a JOIN appeals f ON f.id = a.appeal_id "
                        + "JOIN userslist u ON u.id = a.userid WHERE a.id = ?")) {
            statement.setInt(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return false;
                form = rows.getInt(1);
                user = rows.getInt(2);
            }
        }
        // The website stores each question as a row. Lock the latest row of the applicant's form first.
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id, status FROM appeal_answers WHERE appeal_id = ? AND userid = ? "
                        + "ORDER BY id DESC LIMIT 1 FOR UPDATE")) {
            statement.setInt(1, form);
            statement.setInt(2, user);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next() || rows.getInt(1) != id) return false;
                String status = rows.getString(2);
                if (status != null && !"pending".equals(status)) return false;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE appeal_answers SET status = ?, reason = ? "
                        + "WHERE appeal_id = ? AND userid = ? AND id <= ? AND (status = 'pending' OR status IS NULL)")) {
            statement.setString(1, approved ? "approved" : "rejected");
            statement.setString(2, reason);
            statement.setInt(3, form);
            statement.setInt(4, user);
            statement.setInt(5, id);
            return statement.executeUpdate() > 0;
        }
    }

    private int account(Connection connection, String username) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT id, nick FROM userslist WHERE nick = ? LIMIT 2")) {
            statement.setString(1, username);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return 0;
                int id = rows.getInt(1);
                String nickname = rows.getString(2);
                if (!nickname.matches("[A-Za-z0-9_]{1,16}") || !nickname.equalsIgnoreCase(username)) return 0;
                return rows.next() ? 0 : id;
            }
        }
    }

    static class Announcement {
        final int id;
        final String title;
        final String created;

        Announcement(int id, String title, String created) {
            this.id = id;
            this.title = title;
            this.created = created;
        }
    }

    static final class Application extends Announcement {
        final String applicant;
        final String status;
        final String reason;

        Application(int id, String title, String applicant, String created, String status, String reason) {
            super(id, title, created);
            this.applicant = applicant;
            this.status = status;
            this.reason = reason;
        }
    }

    static final class Answer {
        final String question;
        final String text;

        Answer(String question, String text) {
            this.question = question;
            this.text = text;
        }
    }
}
