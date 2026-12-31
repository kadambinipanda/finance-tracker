package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.common.Api;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.Principal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/v1/imports/statement/jobs")
class StatementJobController {
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));
    private final Map<UUID, Job> jobs = new ConcurrentHashMap<>();

    enum Format { PDF, EXCEL }
    enum State { QUEUED, READING, READY, FAILED }
    record View(UUID id, State status, Object result, String error) {}
    private static class Job {
        final long user;
        final Instant created = Instant.now();
        volatile View view;
        Job(long user, UUID id) { this.user = user; this.view = new View(id, State.QUEUED, null, null); }
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    synchronized View start(Principal principal, @RequestParam MultipartFile file, @RequestParam Format format,
                            @RequestParam(required = false) String password, @RequestParam(defaultValue = "0") int sheet) {
        long user = Api.user(principal);
        if (file.isEmpty() || file.getSize() > 10_000_000) throw Api.invalid("Choose a statement under 10 MB.");
        expire();
        if (jobs.size() >= 40 || jobs.values().stream().filter(job -> job.user == user).count() >= 4) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Wait for an existing statement to finish, then try again.");
        }
        byte[] bytes;
        try { bytes = file.getBytes(); }
        catch (IOException failure) { throw Api.invalid("The statement upload could not be read."); }
        UUID id = UUID.randomUUID();
        var job = new Job(user, id);
        var accepted = job.view;
        jobs.put(id, job);
        try {
            worker.execute(() -> {
                job.view = new View(id, State.READING, null, null);
                try {
                    Object result = format == Format.PDF ? StatementPdfReader.read(bytes, password)
                            : StatementSpreadsheet.read(new ByteArrayInputStream(bytes), password, sheet);
                    job.view = new View(id, State.READY, result, null);
                } catch (ResponseStatusException failure) {
                    job.view = new View(id, State.FAILED, null, failure.getReason());
                } catch (RuntimeException failure) {
                    job.view = new View(id, State.FAILED, null, "The statement could not be processed. Try again or use an Excel or CSV export.");
                } finally {
                    Arrays.fill(bytes, (byte) 0);
                }
            });
        } catch (RejectedExecutionException failure) {
            jobs.remove(id);
            Arrays.fill(bytes, (byte) 0);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "The statement queue is full. Try again shortly.");
        }
        return accepted;
    }

    @GetMapping("/{id}")
    View status(Principal principal, @PathVariable UUID id) {
        var job = jobs.get(id);
        if (job == null || job.user != Api.user(principal)) throw Api.missing("Statement job");
        return job.view;
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(Principal principal, @PathVariable UUID id) {
        var job = jobs.get(id);
        if (job != null && job.user == Api.user(principal) && (job.view.status() == State.READY || job.view.status() == State.FAILED)) {
            jobs.remove(id, job);
        }
    }

    @Scheduled(fixedDelay = 60000)
    void expire() {
        Instant cutoff = Instant.now().minusSeconds(600);
        jobs.entrySet().removeIf(entry -> entry.getValue().created.isBefore(cutoff)
                && (entry.getValue().view.status() == State.READY || entry.getValue().view.status() == State.FAILED));
    }

    @PreDestroy void shutdown() { worker.shutdownNow(); }
}
