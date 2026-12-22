import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

public class App {
    static String key, model;
    static final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();

    record Chunk(String source, String text, List<String> words) {}
    record Hit(Chunk chunk, double score) {}

    static final Set<String> STOP = Set.of(("a an the is are was be to of in on for and or if i my me it can do does "
            + "what how which who when where with from by at this that have has will not").split(" "));

    static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        for (String w : s.toLowerCase().split("[^a-z0-9]+")) {
            if (w.isEmpty() || STOP.contains(w)) continue;
            out.add(w.length() > 3 && w.endsWith("s") ? w.substring(0, w.length() - 1) : w);
        }
        return out;
    }

    static List<Chunk> chunks(int size) throws IOException {
        List<Chunk> out = new ArrayList<>();
        try (var files = Files.list(Path.of("docs"))) {
            for (Path p : files.sorted().toList()) {
                String name = p.getFileName().toString();
                StringBuilder b = new StringBuilder();
                for (String para : Files.readString(p).split("\\R\\s*\\R")) {
                    if (b.length() > 0 && b.length() + para.length() > size) {
                        out.add(new Chunk(name, b.toString(), words(b.toString())));
                        b.setLength(0);
                    }
                    b.append(para.strip()).append('\n');
                }
                if (b.length() > 0) out.add(new Chunk(name, b.toString(), words(b.toString())));
            }
        }
        return out;
    }

    // BM25 ranking
    static List<Hit> search(String query, int size, int k) throws IOException {
        List<Chunk> all = chunks(size);
        double avg = all.stream().mapToInt(c -> c.words().size()).average().orElse(1);
        List<Hit> hits = new ArrayList<>();
        Set<String> terms = new HashSet<>(words(query));
        for (Chunk c : all) {
            double score = 0;
            for (String t : terms) {
                long tf = c.words().stream().filter(t::equals).count();
                if (tf == 0) continue;
                long df = all.stream().filter(x -> x.words().contains(t)).count();
                double idf = Math.log(1 + (all.size() - df + 0.5) / (df + 0.5));
                score += idf * tf * 2.2 / (tf + 1.2 * (0.25 + 0.75 * c.words().size() / avg));
            }
            if (score > 0) hits.add(new Hit(c, score));
        }
        hits.sort((a, b) -> Double.compare(b.score(), a.score()));
        return hits.subList(0, Math.min(k, hits.size()));
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 32) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    // Reads the first JSON string value of the given field
    static String field(String json, String name) {
        var m = java.util.regex.Pattern.compile("\"" + name + "\"\\s*:\\s*\"").matcher(json);
        if (!m.find()) return null;
        StringBuilder b = new StringBuilder();
        for (int i = m.end(); i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') break;
            if (c != '\\') { b.append(c); continue; }
            char e = json.charAt(++i);
            if (e == 'n') b.append('\n');
            else if (e == 't') b.append('\t');
            else if (e == 'u') { b.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16)); i += 4; }
            else if (e != 'r') b.append(e);
        }
        return b.toString();
    }

    static String llm(String system, String user) throws Exception {
        String body = "{\"model\":" + quote(model) + ",\"temperature\":0,\"messages\":["
                + "{\"role\":\"system\",\"content\":" + quote(system) + "},"
                + "{\"role\":\"user\",\"content\":" + quote(user) + "}]}";
        var req = HttpRequest.newBuilder(URI.create("https://openrouter.ai/api/v1/chat/completions"))
                .timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var res = http.send(req, HttpResponse.BodyHandlers.ofString());
        String content = field(res.body(), "content");
        if (res.statusCode() != 200 || content == null) {
            String msg = field(res.body(), "message");
            throw new IOException("OpenRouter " + res.statusCode() + ": " + (msg == null ? "empty reply, try again" : msg));
        }
        return content.strip();
    }

    static String ask(String q, int size, int k) throws Exception {
        List<Hit> hits = search(q, size, k);
        StringBuilder context = new StringBuilder(), sources = new StringBuilder("[");
        for (int i = 0; i < hits.size(); i++) {
            Hit h = hits.get(i);
            context.append("[").append(i + 1).append("] ").append(h.chunk().text()).append('\n');
            if (i > 0) sources.append(',');
            sources.append("{\"source\":").append(quote(h.chunk().source()))
                    .append(",\"score\":").append(Math.round(h.score() * 100) / 100.0)
                    .append(",\"text\":").append(quote(h.chunk().text())).append('}');
        }
        sources.append(']');
        String answer = "I could not find this in the documents.", verdict = "SKIPPED (nothing retrieved)";
        if (!hits.isEmpty()) {
            answer = llm("You help Indian consumers. Answer only from the context, in simple language, and cite chunks like [1]. "
                    + "If the context does not contain the answer, reply exactly: I could not find this in the documents.",
                    "Context:\n" + context + "\nQuestion: " + q);
            try {
                verdict = llm("You are a strict grader. Reply with PASS if every claim in the answer is supported by the context "
                        + "(a refusal also passes), otherwise FAIL. Then a dash and one short reason.",
                        "Context:\n" + context + "\nAnswer: " + answer);
            } catch (Exception e) {
                verdict = "NOT GRADED - " + e.getMessage();
            }
        }
        return "{\"answer\":" + quote(answer) + ",\"verdict\":" + quote(verdict) + ",\"sources\":" + sources + "}";
    }

    static void send(HttpExchange x, int code, String type, byte[] data) throws IOException {
        x.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        x.sendResponseHeaders(code, data.length);
        x.getResponseBody().write(data);
        x.close();
    }

    public static void main(String[] args) throws Exception {
        Path keyFile = Path.of("key.txt");
        key = System.getenv("OPENROUTER_API_KEY");
        if (key == null && Files.exists(keyFile)) key = Files.readString(keyFile).strip();
        if (key == null || key.isBlank()) {
            System.out.print("Paste your OpenRouter API key and press Enter: ");
            key = new Scanner(System.in).nextLine().strip();
            Files.writeString(keyFile, key);
        }
        model = System.getenv().getOrDefault("OPENROUTER_MODEL", "openrouter/free");

        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 8080), 0);
        server.createContext("/", x -> send(x, 200, "text/html", Files.readAllBytes(Path.of("index.html"))));
        server.createContext("/ask", x -> {
            try {
                if (x.getRequestHeaders().getFirst("X-Lab") == null) throw new IOException("Blocked");
                Map<String, String> form = new HashMap<>();
                for (String pair : new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).split("&")) {
                    String[] kv = pair.split("=", 2);
                    form.put(kv[0], URLDecoder.decode(kv.length > 1 ? kv[1] : "", StandardCharsets.UTF_8));
                }
                String json = ask(form.get("q"), Integer.parseInt(form.get("size")), Integer.parseInt(form.get("k")));
                send(x, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                send(x, 500, "application/json", ("{\"error\":" + quote(e.getMessage() != null ? e.getMessage() : "Could not reach OpenRouter. Check your internet. (" + e.getClass().getSimpleName() + ")") + "}").getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
        System.out.println("Running at http://localhost:8080  (Ctrl+C to stop)");
        try { java.awt.Desktop.getDesktop().browse(URI.create("http://localhost:8080")); } catch (Exception ignored) {}
    }
}
