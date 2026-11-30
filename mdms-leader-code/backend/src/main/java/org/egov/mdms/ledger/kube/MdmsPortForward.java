package org.egov.mdms.ledger.kube;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.egov.mdms.ledger.config.LedgerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Keeps a {@code kubectl port-forward} to the mdms-v2 service open while the tool runs, so MDMS
 * writes can go to the service directly instead of through the gateway. kubectl picks a free
 * local port itself (":8080"), so nothing else on the machine can collide with it. The forward
 * is restarted when kubectl exits or mdms-v2 stops answering through it.
 */
@Component
public class MdmsPortForward implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(MdmsPortForward.class);
    private static final Pattern FORWARDING = Pattern.compile("Forwarding from 127\\.0\\.0\\.1:(\\d+) ->");
    private static final Duration HEALTH_INTERVAL = Duration.ofSeconds(15);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(30);
    private static final Duration STABLE_AFTER = Duration.ofSeconds(60);
    private static final Duration READY_WAIT = Duration.ofSeconds(20);
    private static final String SERVICE = "mdms-v2";
    private static final int SERVICE_PORT = 8080;

    public enum State { OFF, STARTING, UP, DOWN }

    /** What the status endpoint shows. */
    public record Snapshot(State state, String context, String namespace, String service, Integer localPort, String error) {
    }

    private final LedgerProperties.Kube kube;
    private final List<String> command;
    private final IntPredicate healthy;
    private final Duration healthInterval;

    private final Object lock = new Object();
    private volatile boolean running;
    private volatile State state;
    private volatile Integer localPort;
    private volatile String lastError;
    private volatile Process process;
    private Thread supervisor;

    @Autowired
    public MdmsPortForward(LedgerProperties properties) {
        this(properties.kube(), kubectlCommand(properties.kube()), healthCheck(properties.mdmsContextPath()), HEALTH_INTERVAL);
    }

    /** For tests: any command that prints kubectl's "Forwarding from 127.0.0.1:PORT ->" line. */
    MdmsPortForward(LedgerProperties.Kube kube, List<String> command, IntPredicate healthy, Duration healthInterval) {
        this.kube = kube;
        this.command = command;
        this.healthy = healthy;
        this.healthInterval = healthInterval;
        this.state = kube.enabled() ? State.STARTING : State.OFF;
    }

    public boolean enabled() {
        return kube.enabled();
    }

    public Snapshot snapshot() {
        return new Snapshot(state, kube.context(), kube.namespace(), SERVICE, localPort, state == State.UP ? null : lastError);
    }

    /** e.g. "egov/mdms-v2 via kubectl context unified-dev-read", for messages. */
    public String describe() {
        return kube.namespace() + "/" + SERVICE + " via kubectl context " + kube.context();
    }

    /**
     * The local port of a working forward, waiting a little if it is still starting.
     * @throws IllegalStateException with a readable reason when there is none
     */
    public int awaitPort() {
        return awaitPort(READY_WAIT);
    }

    int awaitPort(Duration wait) {
        Instant deadline = Instant.now().plus(wait);
        synchronized (lock) {
            while (state != State.UP && running && Instant.now().isBefore(deadline)) {
                try {
                    lock.wait(Math.max(1, Duration.between(Instant.now(), deadline).toMillis()));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            Integer port = localPort;
            if (state == State.UP && port != null) {
                return port;
            }
        }
        throw new IllegalStateException("The kubectl port-forward to " + describe() + " is not running"
                + (lastError == null ? "." : ": " + lastError));
    }

    @Override
    public void start() {
        if (!kube.enabled() || running) {
            return;
        }
        running = true;
        supervisor = new Thread(this::supervise, "mdms-port-forward");
        supervisor.setDaemon(true);
        supervisor.start();
        log.info("Writes to MDMS go to {} (kubectl port-forward)", describe());
    }

    @Override
    public void stop() {
        running = false;
        Process p = process;
        if (p != null) {
            p.destroy();
        }
        if (supervisor != null) {
            supervisor.interrupt();
        }
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void supervise() {
        Duration backoff = Duration.ofSeconds(2);
        while (running) {
            Instant started = Instant.now();
            runOnce();
            if (!running) {
                break;
            }
            setState(State.DOWN, null);
            // A forward that stayed up a while is restarted quickly; one that keeps failing backs off.
            backoff = Duration.between(started, Instant.now()).compareTo(STABLE_AFTER) > 0
                    ? Duration.ofSeconds(2) : min(backoff.multipliedBy(2), MAX_BACKOFF);
            log.warn("kubectl port-forward to {} stopped ({}); retrying in {}s", describe(), lastError, backoff.toSeconds());
            sleep(backoff);
        }
        setState(State.OFF, null);
    }

    private void runOnce() {
        setState(State.STARTING, null);
        Process p;
        try {
            p = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            lastError = "could not run kubectl: " + e.getMessage();
            return;
        }
        process = p;
        Thread reader = new Thread(() -> readOutput(p), "mdms-port-forward-output");
        reader.setDaemon(true);
        reader.start();
        try {
            int failures = 0;
            while (running && p.isAlive()) {
                if (p.waitFor(healthInterval.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    break;
                }
                Integer port = localPort;
                if (port == null) {
                    continue;
                }
                // kubectl keeps running when the pod behind the service goes away, so check the far end too.
                if (healthy.test(port)) {
                    failures = 0;
                    setState(State.UP, port);
                } else if (++failures >= 2) {
                    lastError = "mdms-v2 stopped answering through the port-forward";
                    p.destroy();
                }
            }
            // kubectl exited by itself: let its last lines (the reason) be read before the streams close.
            if (!p.isAlive()) {
                reader.join(2000);
                if (lastError == null) {
                    lastError = "kubectl exited with code " + p.exitValue();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            p.destroy();
            process = null;
            localPort = null;
        }
    }

    private void readOutput(Process p) {
        try (BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = out.readLine()) != null) {
                Matcher m = FORWARDING.matcher(line);
                if (m.find()) {
                    int port = Integer.parseInt(m.group(1));
                    log.info("kubectl port-forward to {} is on 127.0.0.1:{}", describe(), port);
                    setState(healthy.test(port) ? State.UP : State.STARTING, port);
                } else if (line.startsWith("Handling connection")) {
                    log.debug("kubectl: {}", line);
                } else if (!line.isBlank()) {
                    log.warn("kubectl: {}", line);
                    lastError = line.trim();
                }
            }
        } catch (IOException e) {
            // the process ended
        }
    }

    private void setState(State next, Integer port) {
        synchronized (lock) {
            state = next;
            if (port != null) {
                localPort = port;
            }
            lock.notifyAll();
        }
    }

    static Integer portOf(String kubectlLine) {
        Matcher m = FORWARDING.matcher(kubectlLine);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    private static List<String> kubectlCommand(LedgerProperties.Kube kube) {
        if (!kube.enabled()) {
            return List.of();
        }
        // ":<port>" lets kubectl pick a free local port; listening on 127.0.0.1 only.
        return List.of("kubectl", "--context", kube.context(), "--namespace", kube.namespace(),
                "port-forward", "service/" + SERVICE, ":" + SERVICE_PORT, "--address", "127.0.0.1");
    }

    private static IntPredicate healthCheck(String contextPath) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        return port -> {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + contextPath + "/health"))
                        .timeout(Duration.ofSeconds(5)).GET().build();
                return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (Exception e) {
                return false;
            }
        };
    }

    private void sleep(Duration d) {
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }
}
