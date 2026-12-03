package dev.zonely.whiteeffect.lottery;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

final class LotteryDiscordWebhook {
    private final URI webhook;

    LotteryDiscordWebhook(String url) {
        URI endpoint = URI.create(url);
        if (!"https".equalsIgnoreCase(endpoint.getScheme())
                || !"discord.com".equalsIgnoreCase(endpoint.getHost())
                || endpoint.getPort() != -1 || endpoint.getUserInfo() != null
                || endpoint.getRawQuery() != null || endpoint.getFragment() != null
                || !endpoint.getRawPath().matches("/api/(?:v10/)?webhooks/[0-9]+/[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid Discord lottery webhook URL");
        }
        webhook = URI.create(endpoint + "?wait=true");
    }

    // Called off the main server thread with rows from a committed lottery result.
    int publish(String lotteryTitle, URI resultsUrl, List<Winner> winners) throws IOException {
        return send(payload(lotteryTitle, resultsUrl, winners)).status;
    }

    Response publishContent(String text) throws IOException {
        JsonObject body = withMentionsDisabled();
        body.addProperty("content", text.length() > 1900 ? text.substring(0, 1900) : text);
        return send(body);
    }

    private Response send(JsonObject payload) throws IOException {
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) webhook.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(8000);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        connection.setFixedLengthStreamingMode(body.length);
        connection.setDoOutput(true);
        try {
            try (OutputStream stream = connection.getOutputStream()) {
                stream.write(body);
            }
            int status = connection.getResponseCode();
            long retryAfter = 60;
            try {
                retryAfter = Math.max(1, (long) Math.ceil(Double.parseDouble(connection.getHeaderField("Retry-After"))));
            } catch (IllegalArgumentException | NullPointerException ignored) {
                // Use the fallback delay if the server omitted the rate-limit header.
            }
            return new Response(status, retryAfter);
        } catch (IOException failure) {
            throw new IOException("Discord lottery webhook request failed");
        } finally {
            connection.disconnect();
        }
    }

    static JsonObject payload(String lotteryTitle, URI resultsUrl, List<Winner> winners) {
        if (winners.isEmpty() || winners.size() > 12) {
            throw new IllegalArgumentException("A lottery announcement requires 1 to 12 winners");
        }
        JsonObject embed = new JsonObject();
        embed.addProperty("title", truncate(lotteryTitle, 250));
        if (resultsUrl != null) embed.addProperty("url", resultsUrl.toASCIIString());
        embed.addProperty("color", 0xA784E8);
        JsonArray fields = new JsonArray();
        for (Winner winner : winners) {
            JsonObject field = new JsonObject();
            field.addProperty("name", truncate(winner.player, 64) + " · "
                    + String.format(Locale.ROOT, "#%04d", winner.ticket));
            field.addProperty("value", truncate(winner.prize, 240));
            fields.add(field);
        }
        embed.add("fields", fields);
        JsonArray embeds = new JsonArray();
        embeds.add(embed);
        JsonObject message = withMentionsDisabled();
        message.add("embeds", embeds);
        return message;
    }

    private static JsonObject withMentionsDisabled() {
        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray());
        JsonObject message = new JsonObject();
        message.add("allowed_mentions", mentions);
        return message;
    }

    private static String truncate(String input, int length) {
        String flat = input.replace('\r', ' ').replace('\n', ' ').trim();
        return flat.length() > length ? flat.substring(0, length) : flat;
    }

    static final class Winner {
        final String player;
        final long ticket;
        final String prize;

        Winner(String player, long ticket, String prize) {
            this.player = player;
            this.ticket = ticket;
            this.prize = prize;
        }
    }

    static final class Response {
        final int status;
        final long retryAfter;

        Response(int status, long retryAfter) {
            this.status = status;
            this.retryAfter = retryAfter;
        }
    }
}
