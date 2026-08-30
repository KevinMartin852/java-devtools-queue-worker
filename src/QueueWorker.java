import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class QueueWorker {
  private final InfraiClient client;
  private final int maxPerMinute;
  private long windowStarted = System.currentTimeMillis();
  private int used;

  public QueueWorker(InfraiClient client, int maxPerMinute) {
    this.client = client;
    this.maxPerMinute = maxPerMinute;
  }

  public String processOne() throws Exception {
    if (!allowNext()) return "rate-limited: wait for the next minute";
    String envelope = client.consume(1, 30);
    if (!envelope.contains("\"ok\":true")) return "diagnostic: queue rejected the consume request";
    String messageId = client.value(envelope, "message_id");
    String payload = client.value(envelope, "payload");
    String diagnostic = payload.contains("release") ? "release operation recorded" : "build event recorded";
    if (messageId != null) client.ack(messageId);
    return diagnostic;
  }

  boolean allowNext() {
    long now = System.currentTimeMillis();
    if (now - windowStarted >= 60_000) { windowStarted = now; used = 0; }
    if (used >= maxPerMinute) return false;
    used++;
    return true;
  }

  public static void main(String[] args) throws Exception {
    String key = System.getenv("INFRAI_API_KEY");
    if (key == null || key.isBlank()) throw new IllegalStateException("Set INFRAI_API_KEY first");
    QueueWorker worker = new QueueWorker(new InfraiClient(key), 30);
    System.out.println(worker.processOne());
  }

  static final class InfraiClient {
    private static final URI BASE = URI.create("https://api.infrai.cc");
    private final String key;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    InfraiClient(String key) { this.key = key; }

    String consume(int maxMessages, int visibilityTimeout) throws Exception {
      return call("/v1/queue/consume", "{\"queue\":\"developer-tools\",\"max_messages\":" + maxMessages + ",\"visibility_timeout\":" + visibilityTimeout + "}");
    }

    void ack(String messageId) throws Exception {
      call("/v1/queue/ack", "{\"queue\":\"developer-tools\",\"message_id\":\"" + messageId + "\"}");
    }

    private String call(String path, String body) throws Exception {
      int attempt = 0;
      while (true) {
        HttpRequest request = HttpRequest.newBuilder(BASE.resolve(path)).header("Authorization", "Bearer " + key)
            .header("Content-Type", "application/json").timeout(Duration.ofSeconds(20)).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        String envelope = response.body();
        if (envelope.contains("\"ok\":true")) return envelope;
        if (response.statusCode() == 429 && attempt < 4) {
          long delay = 200L << attempt;
          String retry = response.headers().firstValue("Retry-After").orElse(null);
          if (retry != null) try { delay = Math.max(delay, Long.parseLong(retry) * 1000L); } catch (NumberFormatException ignored) { }
          Thread.sleep(delay); attempt++; continue;
        }
        throw new IOException("Infrai request rejected: " + envelope);
      }
    }

    String value(String json, String field) {
      Matcher m = Pattern.compile("\\\"" + field + "\\\"\\s*:\\s*\\\"([^\\\"]*)\\\"").matcher(json);
      return m.find() ? m.group(1) : null;
    }
  }
}
