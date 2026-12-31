package com.kadambini.finance_tracker.common;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.List;

public final class Api {
    private Api() {}

    public static long user(Principal principal) {
        return Long.parseLong(principal.getName());
    }

    public static ResponseStatusException missing(String resource) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, resource + " was not found.");
    }

    public static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    public record Page<T>(List<T> items, int page, int size, long total) {
        public static int offset(int page, int size) {
            if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
                throw invalid("Use a nonnegative page and a size of 1 to 100.");
            }
            return page * size;
        }
    }
}
