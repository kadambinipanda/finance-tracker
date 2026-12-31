package com.kadambini.finance_tracker.budgets;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.YearMonth;
import java.util.List;

@RestController
@RequestMapping("/api/v1/budgets")
class BudgetController {
    private final BudgetService budgets;

    BudgetController(BudgetService budgets) {
        this.budgets = budgets;
    }

    @GetMapping
    Api.Page<BudgetService.Budget> list(Principal principal, @RequestParam YearMonth month,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return budgets.list(Api.user(principal), month, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    BudgetService.Budget create(Principal principal, @Valid @RequestBody BudgetService.Input input) {
        return budgets.create(Api.user(principal), input);
    }

    @PutMapping("/{id}")
    BudgetService.Budget update(Principal principal, @PathVariable long id, @Valid @RequestBody BudgetService.Input input) {
        return budgets.update(Api.user(principal), id, input);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        budgets.delete(Api.user(principal), id);
    }

    @GetMapping("/status")
    List<BudgetService.Status> status(Principal principal, @RequestParam YearMonth month) {
        return budgets.status(Api.user(principal), month);
    }
}
