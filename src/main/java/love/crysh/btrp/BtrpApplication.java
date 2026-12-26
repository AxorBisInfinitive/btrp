package love.crysh.btrp;

import love.crysh.btrp.api.Json;
import love.crysh.btrp.bing.BingTranslationClient;
import love.crysh.btrp.http.LocalHttpServer;
import love.crysh.btrp.translation.TranslationService;

import java.io.IOException;
import java.net.BindException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.function.LongSupplier;

public final class BtrpApplication {
    private static final String VERSION = "0.1.0-SNAPSHOT";

    private BtrpApplication() {}

    public static void main(String[] args) {
        ServerConfig config;
        try {
            config = ServerConfig.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
            return;
        }
        switch (config.action()) {
            case HELP -> System.out.println("Usage: java -jar btrp-" + VERSION + ".jar [--port PORT | --help | --version]");
            case VERSION -> System.out.println("BTRP " + VERSION);
            case RUN -> run(config.port());
        }
    }

    private static void run(int port) {
        LongSupplier clock = System::nanoTime;
        var mapper = Json.mapper();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        try {
            var upstream = new BingTranslationClient(client, mapper, BingTranslationClient.ORIGIN, clock);
            var service = new TranslationService(upstream, clock, TranslationService.DEFAULT_SESSION_CAPACITY);
            try (service; var server = new LocalHttpServer(port, mapper, service, 5)) {
                Thread shutdown = new Thread(() -> {
                    server.close();
                    client.shutdownNow();
                    System.out.println("BTRP stopped");
                }, "btrp-shutdown");
                Runtime.getRuntime().addShutdownHook(shutdown);
                try {
                    server.start();
                    System.out.println("BTRP listening on " + server.uri());
                    new CountDownLatch(1).await();
                } finally {
                    Runtime.getRuntime().removeShutdownHook(shutdown);
                }
            }
        } catch (BindException e) {
            System.err.println("Cannot bind to 127.0.0.1:" + port + "; the port is unavailable");
            System.exit(1);
        } catch (IOException e) {
            System.err.println("Cannot start BTRP on 127.0.0.1:" + port + ": " + e.getMessage());
            System.exit(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            client.shutdownNow();
        }
    }
}
